package com.medizon.web;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.medizon.domain.Medicine;
import com.medizon.dto.Product;
import com.medizon.service.*;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The shop. Shoppers see what the stores delivering to their location sell, priced by the nearest store that has it;
 * without a location (or where nobody delivers yet), everything any store sells.
 */
@Controller
@RequiredArgsConstructor
public class MedicineController {

    private final MedicineService medicineService;
    private final CatalogService catalog;
    private final DeliveryLocations deliveryLocations;
    private final CurrentUser currentUser;
    private final MedicationPlanService planService;
    private final ReturnSettingsService returnSettings;
    private final SubstituteService substitutes;
    private final PriceHistoryService priceHistory;

    @GetMapping("/medicines")
    public String list(@RequestParam(defaultValue = "") String q,
                       @RequestParam(defaultValue = "") String category,
                       @RequestParam(defaultValue = "0") int page,
                       HttpServletRequest request, Model model) {
        String pin = deliveryLocations.pincode(request);
        model.addAttribute("results", catalog.search(q, category, page, pin));
        model.addAttribute("categories", catalog.categories(pin));
        model.addAttribute("q", q);
        model.addAttribute("category", category);
        return "medicines/list";
    }

    @GetMapping("/medicines/{id}")
    public String detail(@PathVariable Long id, Model model, HttpServletRequest request) {
        Medicine m = medicineService.get(id);
        if (!m.isActive()) throw new BusinessException(m.getName() + " is no longer sold.");
        String pin = deliveryLocations.pincode(request);
        Product p = catalog.product(m, pin);
        model.addAttribute("m", p);
        model.addAttribute("returnDays", returnSettings.get().getReturnWindowDays());
        // When it would arrive, from the store that would deliver it
        if (p.isInStock()) catalog.estimate(p.getOffer()).ifPresent(e -> model.addAttribute("delivery", e));
        // Other brands with the same salt, strength and form, sold here, compared per tablet / ml
        model.addAttribute("subs", substitutes.find(m, pin));
        // Dose reminders are offered once the medicine has been delivered for someone in the household (not "Others")
        currentUser.find().filter(u -> !u.isStaff())
                .flatMap(u -> planService.suggestedMember(u, m.getId()))
                .ifPresent(memberId -> model.addAttribute("reminderMemberId", memberId));
        return "medicines/detail";
    }

    /** The price over the last year, as the shopper's store charges it: chart, monthly view and every change. */
    @GetMapping("/medicines/{id}/price-history")
    public String priceHistory(@PathVariable Long id, Model model, HttpServletRequest request) {
        Medicine m = medicineService.get(id);
        if (!m.isActive()) throw new BusinessException(m.getName() + " is no longer sold.");
        Product p = catalog.product(m, deliveryLocations.pincode(request));
        PriceHistoryService.History h = priceHistory.history(p);
        model.addAttribute("m", p);
        model.addAttribute("h", h);
        model.addAttribute("chartJson", chartJson(h));
        return "medicines/price-history";
    }

    /** What price-history.js draws: the steps, and each month's low, high and average. */
    private static String chartJson(PriceHistoryService.History h) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("from", h.from().toString());
        data.put("to", h.to().toString());
        data.put("trackedSince", h.trackedSince().toString());
        data.put("current", h.current());
        data.put("steps", h.steps().stream().map(s -> Map.of("t", s.at().withNano(0).toString(), "p", s.price())).toList());
        data.put("months", h.months().stream().map(mo -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", mo.label());
            row.put("tracked", mo.tracked());
            row.put("low", mo.low());
            row.put("high", mo.high());
            row.put("avg", mo.average());
            row.put("changes", mo.changes());
            return row;
        }).toList());
        return JSON.writeValueAsString(data);
    }

    private static final ObjectMapper JSON = JsonMapper.builder().build();
}
