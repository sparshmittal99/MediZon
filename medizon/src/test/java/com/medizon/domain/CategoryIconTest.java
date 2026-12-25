package com.medizon.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class CategoryIconTest {

    @ParameterizedTest
    @CsvSource({
            "Acidity & Gastric, bi-cup-hot", "Allergy & Cold, bi-flower1", "Allergy, bi-flower1",
            "Antibiotics, bi-bandaid", "Antiseptic & Wound Care, bi-shield-check",
            "Cough & Cold, bi-lungs", "Cold & cough, bi-lungs", "COLD AND COUGH, bi-lungs",
            "Devices, bi-activity", "Diabetes, bi-droplet-half", "Heart & blood pressure, bi-heart-pulse",
            "Hydration & Electrolytes, bi-cup-straw", "Pain & Fever, bi-thermometer-half", "Pain & fever, bi-thermometer-half",
            "Stomach care, bi-cup-hot", "Thyroid, bi-shield-plus", "Topical Pain Relief, bi-prescription2",
            "Vitamins & Supplements, bi-sun", "Ear drops, bi-ear", "Something else, bi-capsule", ", bi-capsule"})
    void picksTheIconByTheWordsInTheName(String name, String icon) {
        assertThat(Category.iconFor(name)).isEqualTo(icon);
    }
}
