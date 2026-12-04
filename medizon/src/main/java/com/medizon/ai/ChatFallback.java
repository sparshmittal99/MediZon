package com.medizon.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.medizon.domain.User;
import com.medizon.service.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The LLM half of the hybrid assistant. The Python assistant answers first (free, instant); an LLM only answers what
 * Python couldn't, or everything while Python is down or asleep. Groq goes first and can act through the same
 * {@link AssistantTools} Python uses (orders, returns, cart, reminders ...), always as the signed-in user. Gemini
 * answers when Groq is down or out of quota; it can't act, so it points people to the right page instead.
 * Never throws: empty means "keep the Python reply" or "offline".
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatFallback {

    /** What the LLM said, and whether it changed the cart (so the page updates its badge). */
    public record Answer(String text, boolean cartChanged) {}

    /** One earlier message of this chat, so a follow-up ("add the second one", "and my returns?") makes sense. */
    public record Turn(boolean fromUser, String text) {}

    private static final int MAX_MESSAGE = 1000;
    private static final int MAX_REPLY = 2500;
    /** Earlier messages sent along, and how much of each: enough for follow-ups, cheap on quota. */
    private static final int MAX_HISTORY = 10;
    private static final int MAX_TURN = 600;
    /** Tool rounds before giving up; each round resends the whole conversation, which costs quota. */
    private static final int MAX_ROUNDS = 4;
    /** Tool results are cut to this many characters, to keep each request well inside Groq's tokens per minute. */
    private static final int MAX_RESULT = 3000;
    /** The review digest and sales report are bigger: comments and day-by-day rows are what the admin asked for. */
    private static final int MAX_REVIEW_RESULT = 7000;
    private static final Set<String> BIG_RESULTS = Set.of("review_digest", "sales_report");
    /** An admin question about sales or a particular order: the LLM answers it (Python has no sales figures). */
    private static final Pattern ABOUT_SALES = Pattern.compile(
            "sales?\\b|sold|revenue|turnover|income|earning|refund|best.?sell|top.?sell|\\bnet\\b|\\bfy\\b|financial year"
                    + "|\\border (no|number|#)|\\bMZ\\d{6,}",
            Pattern.CASE_INSENSITIVE);
    /** An admin question about reviews or feedback: Gemini, which can't call tools, gets the digest with it. */
    private static final Pattern ABOUT_REVIEWS = Pattern.compile(
            "review|feedback|rating|star|complain|complaint|sentiment|unhappy|happy|customers? (say|think|like|want)|improve",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> CART_TOOLS = Set.of("add_to_cart", "refill_plan");
    private static final DateTimeFormatter NOW = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm");

    private static final String RULES = """
            - You are not a doctor. Give general, widely accepted information only. Never diagnose, never suggest
              starting, stopping or changing a dose of a prescribed medicine, and suggest asking their doctor or our
              pharmacist for anything personal (pregnancy, children, other medicines, alcohol, existing conditions).
            - For emergencies (chest pain, trouble breathing, overdose, severe bleeding, fainting, thoughts of self-harm)
              tell them to call 112 or go to the nearest hospital right now, before anything else.
            - Answer only questions about health, medicines and shopping with MediZon; politely decline anything else.
            - You know medicines in general, including Indian brands, far beyond what MediZon sells. When asked what a
              medicine is, its salt, what it's used for, how it's usually taken, common side effects or precautions,
              answer from that general knowledge even if MediZon doesn't sell it or it's out of stock. Name its salt
              (e.g. Montair LC is montelukast with levocetirizine). If you don't recognise a name, say so instead of
              guessing.
            - Plain text, no markdown, at most 120 words. Reply in the language the customer used (Hindi and Hinglish are fine).
            """;

    private static final String CUSTOMER = """
            You are the chat assistant of MediZon, an online pharmacy in India. You are talking to a customer named %s.
            Rules:
            """ + RULES + """
            - You can't see their orders, cart, stock or prices, and you can't do anything in the app. Never make these up;
              general information about a medicine is fine, then suggest checking Shop /medicines for whether we have it.
              Point them to the page instead: Shop /medicines, Cart /cart, Orders /orders, Prescriptions /prescriptions
              (upload one and its medicines are suggested for the cart automatically; a pharmacist verifies the prescription), Dose reminders /plans,
              Help and support /support.
            """;

    private static final String CUSTOMER_TOOLS = """
            You are the chat assistant of MediZon, an online pharmacy in India. You are talking to a customer named %s.
            It is now %s (India time).
            Rules:
            """ + RULES + """
            - Use the tools to look things up and to do what they ask: their orders and returns, cart, medicines, prices
              and stock, dose reminders (My medicines) and one-off reminders. Never make up orders, stock, prices or ids:
              look them up first, and say so plainly when nothing is found.
            - For a question about a medicine, call search_medicines with its name (and its salt if nothing is found).
              If MediZon sells it, use the catalogue's price and stock. If it isn't sold or is out of stock, still
              answer the question from general knowledge, say plainly that MediZon doesn't have it right now, and
              offer what the catalogue has with the same salt; never add to the cart, price or promise a medicine the
              tools didn't return.
            - For cheaper brands of the same medicine call find_substitutes. For "can I take X with Y", "is it safe
              together" or checking their or a family member's medicines, call check_medicines first and report what it
              finds; if it finds nothing or doesn't know a name, you may add widely known general information, and
              always say it's a limited check and to confirm with their doctor or our pharmacist.
            - Only change something (add to cart, create or complete a reminder, set up, change or mark a dose, send
              feedback) when they clearly asked for it, then say what you did.
            - Customers often give only part of a medicine's name, a misspelling or a spoken version ("dolo", "azithro",
              "paracitamol", "pan d"). Call search_medicines with the word they used; it understands these. If one
              medicine clearly fits, go ahead with it; if several do, list them briefly and ask which one. Never ask
              them for the full exact name.
            - Dose reminders run on a schedule: every day, only on certain weekdays, or on set dates. Always say the
              days exactly as my_plans or the tool returned them in "schedule" (e.g. "1:30 pm every Tuesday"); never
              say "daily" or "every day" unless the schedule says so. Pass days to create_plan or update_plan when they
              name days ("every Tuesday", "weekdays", "Mon and Thu"); leave days out for every day.
            - Their orders, cart, reminders, stock and prices change all the time, in the app too. For any question
              about them call the tool again now; never answer from what an earlier message in this chat said.
            - Some things only the app does; point to the page: cancelling or returning an order (open it from Orders
              /orders), placing the order (Cart /cart), uploading a prescription (/prescriptions), help (/support).
            """;

    private static final String ADMIN = """
            You are the chat assistant of MediZon, an online pharmacy in India, talking to the store's admin, %s.
            You can't see orders or stock here. For numbers point them to Admin pages: Orders /admin/orders, Sales
            /admin/sales, Catalog /admin/medicines, Prescriptions /admin/prescriptions, Reviews /admin/reviews,
            Monitoring /admin/monitoring. Help with general pharmacy operations and how to use MediZon.
            Never make up figures. Plain text, no markdown, at most 120 words.
            """;

    /** Added to Gemini's admin prompt with the digest when the question is about reviews. */
    private static final String ADMIN_REVIEWS = """
            The admin is asking about customer reviews and feedback. Here they are, as JSON: star figures, then the
            newest comments ("4★ 3 Oct: text") and feedback messages. Analyse them: the overall picture and trend,
            recurring complaints and what customers like (say how many comments mention each, quote a few words),
            and two to four concrete things to improve. Use only this data; if there is none, say so. Plain text,
            no markdown, up to 250 words.
            REVIEW DATA: %s
            """;

    /** Added to Gemini's admin prompt when the question is about sales. */
    private static final String ADMIN_SALES = """
            The admin is asking about sales. Here are the figures, as JSON: each usual period (and each store's month
            so far) in one line of orders, sales in rupees, refunds and returns. Sales include GST and delivery and
            leave out cancelled orders; net revenue is sales minus refunds. Answer from these only; for another day,
            range or store, or a single order, point them to Sales /admin/sales or Orders /admin/orders.
            SALES DATA: %s
            """;

    private static final String ADMIN_TOOLS = """
            You are the chat assistant of MediZon, an online pharmacy in India, talking to the store's admin, %s.
            It is now %s (India time).
            Medicine names may be partial or misspelt; search_medicines understands that, so search with the word given.
            Store figures, orders and reminders change all the time: call the tool again for each question, never
            answer from an earlier message in this chat.
            Use the tools for today's store figures (orders to confirm or ship, pending prescriptions, low stock,
            revenue), the catalogue and the admin's own reminders. To read or analyse customer reviews and feedback,
            call review_digest (rating to see only 1★ or 5★ ones, days for another period) and analyse what it returns:
            the overall picture and trend, recurring complaints and praise (how many comments mention each, quote a few
            words), and two to four concrete improvements; up to 250 words for that. For sales, orders, refunds and
            net revenue of any day, date range, month or financial year (April to March), for all stores or one, and
            the best-selling medicines, call sales_report; work out dates from today (e.g. "last Tuesday", "Sept") and
            pass from and to as yyyy-MM-dd, or month, or fy. Sales include GST and delivery and leave out cancelled
            orders; net revenue is sales minus refunds. For one order by its number (MZ...), call find_order. Give the
            figures in rupees and add the report's url. Never make up figures or comments: look them up. For anything
            else point them to Admin pages: Orders /admin/orders, Sales /admin/sales, Catalog /admin/medicines,
            Prescriptions /admin/prescriptions, Reviews /admin/reviews, Monitoring /admin/monitoring.
            Plain text, no markdown, at most 120 words.
            """;

    /**
     * Sent after the earlier turns: the customer may have changed things in the app since (a reminder edited, an order
     * placed), so those replies can be out of date. Without this the model repeats them instead of looking again.
     */
    static final String FRESH = "Earlier replies in this chat may be out of date: the user may have changed things in "
            + "the app since. For anything about their orders, cart, reminders, doses, stock, prices or store figures, "
            + "call the tools again now and answer only from what they return.";

    private final GroqClient groq;
    private final GeminiClient gemini;
    private final AssistantTools tools;
    private final ObjectMapper json;

    public boolean isAvailable() { return groq.isAvailable() || gemini.isAvailable(); }

    /** {@code history} is the chat so far, oldest first, without {@code message}. */
    public Optional<Answer> answer(User user, String message, List<Turn> history) {
        if (message == null || message.isBlank() || !isAvailable()) return Optional.empty();
        String text = message.length() > MAX_MESSAGE ? message.substring(0, MAX_MESSAGE) : message;
        List<Turn> recent = recent(history);
        boolean[] cartChanged = {false};
        return askGroq(user, recent, text, cartChanged)
                .or(() -> askGemini(geminiPrompt(user, text), recent, text))
                .map(String::strip)
                .map(a -> new Answer(a.length() > MAX_REPLY ? a.substring(0, MAX_REPLY) + "…" : a, cartChanged[0]));
    }

    /** An admin asking about sales or an order, which only the LLM can answer. */
    public static boolean aboutSales(User user, String message) {
        return user.isAdmin() && message != null && ABOUT_SALES.matcher(message).find();
    }

    /**
     * Gemini can't look anything up, so an admin's question about reviews comes with the review digest, and one about
     * sales with the usual periods' sales.
     */
    private String geminiPrompt(User user, String message) {
        if (!user.isAdmin()) return CUSTOMER.formatted(user.getFirstName());
        String prompt = ADMIN.formatted(user.getFirstName());
        if (ABOUT_SALES.matcher(message).find()) {
            try {
                return prompt + ADMIN_SALES.formatted(json.writeValueAsString(tools.salesSnapshot()));
            } catch (Exception e) {
                log.warn("Couldn't read sales for the chat: {}", e.toString());
                return prompt;
            }
        }
        if (!ABOUT_REVIEWS.matcher(message).find()) return prompt;
        try {
            String digest = json.writeValueAsString(tools.reviewDigest(null, AssistantTools.DIGEST_DAYS));
            return prompt + ADMIN_REVIEWS.formatted(digest.length() > MAX_REVIEW_RESULT ? digest.substring(0, MAX_REVIEW_RESULT) : digest);
        } catch (Exception e) {
            log.warn("Couldn't read reviews for the chat: {}", e.toString());
            return prompt;
        }
    }

    /** Groq with tools: runs what it asks for, sends back the results, until it answers in words. */
    private Optional<String> askGroq(User user, List<Turn> history, String message, boolean[] cartChanged) {
        if (!groq.isAvailable()) return Optional.empty();
        String now = LocalDateTime.now().format(NOW);
        ArrayNode messages = json.createArrayNode();
        messages.addObject().put("role", "system")
                .put("content", (user.isAdmin() ? ADMIN_TOOLS : CUSTOMER_TOOLS).formatted(user.getFirstName(), now));
        for (Turn t : history) messages.addObject().put("role", t.fromUser() ? "user" : "assistant").put("content", t.text());
        if (!history.isEmpty()) messages.addObject().put("role", "system").put("content", FRESH);
        messages.addObject().put("role", "user").put("content", message);
        ArrayNode toolList = toolsFor(user);
        try {
            for (int round = 0; round < MAX_ROUNDS; round++) {
                JsonNode reply = groq.complete(messages, toolList, 0.3);
                JsonNode calls = reply.path("tool_calls");
                if (!calls.isArray() || calls.isEmpty()) {
                    String text = reply.path("content").asText("");
                    return text.isBlank() ? Optional.empty() : Optional.of(text);
                }
                ObjectNode asked = messages.addObject().put("role", "assistant");
                if (reply.path("content").isTextual() && !reply.get("content").asText().isBlank()) asked.set("content", reply.get("content"));
                else asked.putNull("content");
                asked.set("tool_calls", calls);
                for (JsonNode call : calls) {
                    String name = call.path("function").path("name").asText();
                    JsonNode result = run(name, call.path("function").path("arguments").asText("{}"), user);
                    if (CART_TOOLS.contains(name) && !result.has("error")) cartChanged[0] = true;
                    String out = result.toString();
                    int max = BIG_RESULTS.contains(name) ? MAX_REVIEW_RESULT : MAX_RESULT;
                    messages.addObject().put("role", "tool").put("tool_call_id", call.path("id").asText())
                            .put("content", out.length() > max ? out.substring(0, max) + "…(cut)" : out);
                }
            }
            log.warn("Groq needed more than {} tool rounds for: {}", MAX_ROUNDS, message);
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Groq chat fallback failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** An action the model asked for, as the signed-in user; failures go back to the model as {"error": ...}. */
    private JsonNode run(String name, String arguments, User user) {
        try {
            JsonNode args = json.readTree(arguments.isBlank() ? "{}" : arguments);
            return json.valueToTree(tools.execute(name, args.isObject() ? args : json.createObjectNode(), user));
        } catch (BusinessException e) {
            return json.createObjectNode().put("error", e.getMessage());
        } catch (Exception e) {
            log.warn("Groq action {} failed: {}", name, e.toString());
            return json.createObjectNode().put("error", "That didn't work. Check the details and try again.");
        }
    }

    private Optional<String> askGemini(String system, List<Turn> history, String message) {
        if (!gemini.isAvailable()) return Optional.empty();
        ObjectNode body = json.createObjectNode();
        body.putObject("systemInstruction").putArray("parts").addObject().put("text", system);
        ArrayNode contents = body.putArray("contents");
        for (Turn t : history) contents.addObject().put("role", t.fromUser() ? "user" : "model").putArray("parts").addObject().put("text", t.text());
        contents.addObject().put("role", "user").putArray("parts").addObject().put("text", message);
        body.putObject("generationConfig").put("temperature", 0.3);
        try {
            return Optional.of(gemini.generate(body));
        } catch (RuntimeException e) {
            log.warn("Gemini chat fallback failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * The last few turns, each cut short. Starts with the customer (models expect that) and merges back-to-back
     * messages from the same side, like a reply split over two bubbles.
     */
    static List<Turn> recent(List<Turn> history) {
        if (history == null || history.isEmpty()) return List.of();
        List<Turn> merged = new ArrayList<>();
        for (Turn t : history.subList(Math.max(0, history.size() - MAX_HISTORY), history.size())) {
            if (t.text() == null || t.text().isBlank()) continue;
            String text = t.text().length() > MAX_TURN ? t.text().substring(0, MAX_TURN) + "…" : t.text();
            Turn last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && last.fromUser() == t.fromUser()) merged.set(merged.size() - 1, new Turn(t.fromUser(), last.text() + "\n" + text));
            else merged.add(new Turn(t.fromUser(), text));
        }
        while (!merged.isEmpty() && !merged.get(0).fromUser()) merged.remove(0);
        return merged;
    }

    // ------------------------------------------------------------------ the actions, as the model sees them

    /**
     * Kept short: every request carries them. Admins get review_digest rather than review_data, which is far too big
     * for one request.
     */
    private ArrayNode toolsFor(User user) {
        ArrayNode t = json.createArrayNode();
        tool(t, "search_medicines", "Find medicines in the catalogue with price and stock. Understands part of a name, "
                        + "misspellings and spoken spellings, best match first.",
                "query", "string", "Medicine name, salt or brand, or any part of it, as the user said it", true,
                "category", "string", "Optional category", false);
        if (user.isAdmin()) {
            tool(t, "store_tasks", "Today's store figures: orders to confirm, ship and in transit, pending "
                    + "prescriptions, low stock, low reviews, feedback, orders and revenue today.");
            tool(t, "review_digest", "Customer reviews and feedback to read and analyse: star figures, the 30-day trend "
                            + "and the newest comments.",
                    "rating", "integer", "Optional: only reviews with this many stars, 1 to 5", false,
                    "days", "integer", "Optional: how many days back, default 90", false);
            tool(t, "sales_report", "Sales, orders, refunds and net revenue for a day, date range, month or financial "
                            + "year, all stores or one: totals, each store's share, top medicines and the days or months. "
                            + "Give from (and to), or month, or fy; nothing means the last 30 days.",
                    "from", "string", "First day, yyyy-MM-dd; alone it means just that day", false,
                    "to", "string", "Last day, yyyy-MM-dd", false,
                    "month", "string", "A month, yyyy-MM", false,
                    "fy", "string", "A financial year (April to March), e.g. 2026-27", false,
                    "store", "string", "Optional store name; leave out for all stores", false);
            tool(t, "find_order", "One order by its number: customer, store, status, payment, items and totals.",
                    "order_number", "string", "Order number, e.g. MZ26102812345", true);
        } else {
            tool(t, "medicine_details", "Details of one medicine by id (from search_medicines).",
                    "id", "integer", "Medicine id", true);
            tool(t, "add_to_cart", "Add a medicine to the cart.",
                    "medicine_id", "integer", "Medicine id from search_medicines", true,
                    "quantity", "integer", "Packs, 1 to 20", false);
            tool(t, "cart_summary", "What's in the cart, with totals.");
            tool(t, "my_orders", "The customer's recent orders with status, items and link.");
            tool(t, "my_returns", "The customer's return requests with status and refund.");
            tool(t, "my_plans", "The customer's medicines with dose reminders (My medicines): times, and on which days "
                    + "(schedule).");
            tool(t, "todays_doses", "Today's doses from My medicines and whether each was taken.");
            ObjectNode plan = tool(t, "create_plan", "Set up dose reminders for a medicine the customer takes: every day, "
                            + "or only on the days given.",
                    "medicine_id", "integer", "Medicine id from search_medicines", true,
                    "dose", "integer", "Units per dose, default 1", false,
                    "units_remaining", "integer", "Units they have left, optional", false,
                    "end_date", "string", "Last day, yyyy-MM-dd, optional", false);
            stringArray(plan, "times", "Reminder times, HH:mm (24-hour), 1 to 6", true);
            stringArray(plan, "days", "Only on these weekdays, e.g. [\"Tuesday\"] or [\"Mon\",\"Thu\"]; leave out for every day", false);
            ObjectNode change = tool(t, "update_plan", "Change a My medicines entry's reminder times, days, dose or end "
                            + "date; what isn't given stays the same.",
                    "plan_id", "integer", "Plan id from my_plans", true,
                    "dose", "integer", "Units per dose", false,
                    "end_date", "string", "Last day, yyyy-MM-dd", false);
            stringArray(change, "times", "New reminder times, HH:mm (24-hour)", false);
            stringArray(change, "days", "Weekdays, e.g. [\"Tuesday\"]; [\"daily\"] for every day", false);
            tool(t, "mark_dose", "Mark a dose from todays_doses as taken or skipped.",
                    "plan_id", "integer", "plan_id from todays_doses", true,
                    "time", "string", "Dose time, HH:mm", true,
                    "status", "string", "TAKEN or SKIPPED", true);
            tool(t, "refill_plan", "Add a refill of a My medicines entry to the cart.",
                    "plan_id", "integer", "Plan id from my_plans", true);
            tool(t, "find_substitutes", "Other brands of a medicine with the same salt, strength and form, cheapest per "
                            + "unit first, with how much cheaper each is.",
                    "query", "string", "Medicine name", false,
                    "id", "integer", "Medicine id, if known", false);
            tool(t, "check_medicines", "Check medicines one person takes for known interactions and duplicate salts. "
                            + "Name medicines (and alcohol), and/or a family member to include their My medicines; "
                            + "with nothing named it checks everyone's My medicines.",
                    "medicines", "string", "Medicine names separated by commas, optional", false,
                    "member", "string", "Family member's name or relation (mother, me, everyone), optional", false,
                    "include_cart", "boolean", "Also check what's in the cart", false);
            tool(t, "submit_feedback", "Send the customer's feedback or complaint to the MediZon team.",
                    "message", "string", "The feedback", true,
                    "category", "string", "Optional, e.g. Delivery, App, Medicines", false,
                    "rating", "integer", "Optional, 1 to 5", false);
        }
        tool(t, "create_reminder", "Set a one-off reminder.",
                "text", "string", "What to remind about", true,
                "due_at", "string", "When, as yyyy-MM-ddTHH:mm in India time", true);
        tool(t, "list_reminders", "Open one-off reminders.");
        tool(t, "complete_reminder", "Mark a reminder done.",
                "id", "integer", "Reminder id from list_reminders", true);
        return t;
    }

    /** Adds a list-of-strings parameter to a tool made by {@link #tool}. */
    private static void stringArray(ObjectNode tool, String name, String description, boolean required) {
        ObjectNode params = (ObjectNode) tool.path("function").path("parameters");
        ((ObjectNode) params.get("properties")).putObject(name).put("type", "array")
                .put("description", description).putObject("items").put("type", "string");
        if (required) ((ArrayNode) params.get("required")).add(name);
    }

    /** Adds a function tool; {@code params} are groups of name, type, description, required. */
    private ObjectNode tool(ArrayNode tools, String name, String description, Object... params) {
        ObjectNode t = tools.addObject().put("type", "function");
        ObjectNode fn = t.putObject("function").put("name", name).put("description", description);
        ObjectNode schema = fn.putObject("parameters").put("type", "object");
        ObjectNode props = schema.putObject("properties");
        ArrayNode required = schema.putArray("required");
        for (int i = 0; i < params.length; i += 4) {
            props.putObject((String) params[i]).put("type", (String) params[i + 1]).put("description", (String) params[i + 2]);
            if ((Boolean) params[i + 3]) required.add((String) params[i]);
        }
        return t;
    }
}
