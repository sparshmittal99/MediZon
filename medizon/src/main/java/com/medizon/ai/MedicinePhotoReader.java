package com.medizon.ai;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Base64;

/**
 * Reads which medicine is in a photo (a strip, box, bottle or tube) with Gemini, for searching by camera. It only
 * names the medicine; {@code SearchApi} matches the name to the catalogue, so no catalogue goes to Gemini.
 */
@Component
@RequiredArgsConstructor
public class MedicinePhotoReader {

    private static final String PROMPT = """
            You help shoppers of an Indian online pharmacy search by photo. The attached photo should show a medicine
            or health product: a tablet strip, box, bottle, tube, sachet or its label.
            - kind: "medicine" if it shows such a product, "prescription" if it is a doctor's prescription, otherwise "other".
            - name: the brand name exactly as printed, with its strength if printed, e.g. "Dolo 650" or "Crocin Advance".
              Empty if you can't read it.
            - genericName: the salt or active ingredients as printed, e.g. "Paracetamol" or "Amoxycillin + Clavulanic Acid".
            - strength: e.g. "650 mg" or "500 mg/125 mg"; empty if not printed.
            - confidence: "high" if clearly readable, "medium" if partly, "low" if you are guessing.
            Read only what is printed. Never guess a brand from the pill's colour or shape.
            For a prescription, leave name, genericName and strength empty.
            """;

    /** What the photo shows. {@code kind}: medicine, prescription or other. */
    public record Reading(String kind, String name, String genericName, String strength, String confidence) {
        public boolean isMedicine() { return "medicine".equals(kind); }
        public boolean isPrescription() { return "prescription".equals(kind); }
    }

    private final GeminiClient gemini;
    private final ObjectMapper json;

    /** Configured and not resting after a failure. */
    public boolean isAvailable() { return gemini.isAvailable(); }

    /** @throws GeminiClient.GeminiUnavailableException when Gemini is down, busy or out of quota */
    public Reading read(byte[] photo, String contentType) {
        ObjectNode body = json.createObjectNode();
        ArrayNode parts = body.putArray("contents").addObject().putArray("parts");
        parts.addObject().put("text", PROMPT);
        parts.addObject().putObject("inline_data")
                .put("mime_type", contentType)
                .put("data", Base64.getEncoder().encodeToString(photo));
        ObjectNode config = body.putObject("generationConfig");
        config.put("temperature", 0);
        config.put("responseMimeType", "application/json");
        config.set("responseSchema", schema());

        String text = gemini.generate(body);
        try {
            return json.readValue(text, Reading.class);
        } catch (Exception e) {
            throw new IllegalStateException("Gemini's photo reading wasn't valid JSON", e);
        }
    }

    private ObjectNode schema() {
        ObjectNode root = obj("OBJECT");
        ObjectNode p = root.putObject("properties");
        ObjectNode kind = obj("STRING");
        kind.putArray("enum").add("medicine").add("prescription").add("other");
        p.set("kind", kind);
        for (String f : new String[]{"name", "genericName", "strength"}) p.set(f, obj("STRING"));
        ObjectNode confidence = obj("STRING");
        confidence.putArray("enum").add("high").add("medium").add("low");
        p.set("confidence", confidence);
        root.putArray("required").add("kind").add("name").add("genericName").add("confidence");
        return root;
    }

    private ObjectNode obj(String type) { return json.createObjectNode().put("type", type); }
}
