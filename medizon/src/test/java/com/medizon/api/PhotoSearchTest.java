package com.medizon.api;

import com.medizon.ai.MedicinePhotoReader.Reading;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PhotoSearchTest {

    @Test
    void searchesTheBrandAsPrintedThenTheBrandAloneThenTheSalt() {
        Reading r = new Reading("medicine", "Dolo 650", "Paracetamol", "650 mg", "high");
        assertThat(SearchApi.candidates(r)).containsExactly("Dolo 650", "Dolo", "Paracetamol 650 mg", "Paracetamol");
    }

    @Test
    void aBrandWithoutAStrengthIsSearchedOnce() {
        Reading r = new Reading("medicine", "Crocin Advance", "Paracetamol", null, "medium");
        assertThat(SearchApi.candidates(r)).containsExactly("Crocin Advance", "Paracetamol");
    }

    @Test
    void anUnreadableNameFallsBackToTheSalt() {
        Reading r = new Reading("medicine", "", "Cetirizine", "10 mg", "low");
        assertThat(SearchApi.candidates(r)).containsExactly("Cetirizine 10 mg", "Cetirizine");
    }

    @Test
    void nothingReadableMeansNothingToSearch() {
        assertThat(SearchApi.candidates(new Reading("other", null, null, null, "low"))).isEmpty();
    }
}
