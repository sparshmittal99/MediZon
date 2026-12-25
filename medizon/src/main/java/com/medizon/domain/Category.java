package com.medizon.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A product category in the master catalogue ("Pain & Fever"). The admin adds them, and a product saved or imported
 * with a new category adds it too. Products keep the name itself ({@link Medicine#getCategory()}), so a category can
 * exist before any product is in it. Names are unique whatever their case.
 */
@Entity
@Table(name = "categories")
@Getter @Setter @NoArgsConstructor
public class Category {

    /** Longest name the admin can type for a new category. */
    public static final int MAX_NAME = 60;

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String name;

    public Category(String name) { this.name = name; }

    /**
     * Icons by the words in a name, first match wins. Admins name categories freely ("Cold & cough", "Cough & Cold"),
     * so names are never compared whole.
     */
    private static final Map<Pattern, String> ICONS = new LinkedHashMap<>();
    static {
        icon("bi-activity", "device|monitor|equipment");
        icon("bi-droplet-half", "diabet|sugar|insulin");
        icon("bi-heart-pulse", "heart|cardi|blood pressure|bp\\b|hypertension|cholesterol");
        icon("bi-shield-plus", "thyroid");
        icon("bi-flower1", "allerg");
        icon("bi-lungs", "cough|cold\\b|asthma|respirat|lung");
        icon("bi-shield-check", "antiseptic|wound|first aid");
        icon("bi-bandaid", "antibiotic|infection");
        icon("bi-prescription2", "topical|skin|derma|ointment");
        icon("bi-cup-hot", "acid|gastr|stomach|digest");
        icon("bi-cup-straw", "hydrat|electrolyte");
        icon("bi-sun", "vitamin|supplement|nutrition");
        icon("bi-eye", "eye");
        icon("bi-ear", "ear\\b");
        icon("bi-emoji-smile", "dental|oral|baby|child");
        icon("bi-gender-female", "wom[ae]n|feminine");
        icon("bi-moon-stars", "sleep|mental|stress");
        icon("bi-thermometer-half", "fever|pain");
    }

    private static void icon(String icon, String wordStarts) {
        ICONS.put(Pattern.compile("\\b(?:" + wordStarts + ")", Pattern.CASE_INSENSITIVE), icon);
    }

    /** The Bootstrap icon for a category's tile; a capsule when no word in the name is known. */
    public static String iconFor(String name) {
        if (name != null) for (var e : ICONS.entrySet()) if (e.getKey().matcher(name).find()) return e.getValue();
        return "bi-capsule";
    }
}
