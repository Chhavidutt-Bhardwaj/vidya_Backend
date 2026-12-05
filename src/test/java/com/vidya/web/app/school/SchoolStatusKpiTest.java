package com.vidya.web.app.school;

import com.vidya.master.school.entity.SchoolStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The school list's KPI cards: Total counts every status, and the status cards add up to it. */
class SchoolStatusKpiTest {

    private static final SchoolListQuery UNFILTERED = SchoolListQuery.parse(null, null, null, null, null, null, null);

    @Test
    @DisplayName("Every SchoolStatus has exactly one card and the cards reconcile with Total")
    void everyStatusCountedAndReconciled() {
        Map<SchoolStatus, Long> counts = new EnumMap<>(SchoolStatus.class);
        long expectedTotal = 0;
        long value = 1;
        for (SchoolStatus status : SchoolStatus.values()) {
            counts.put(status, value); // distinct powers of two: any missing or double-counted card shows
            expectedTotal += value;
            value *= 2;
        }

        List<SchoolWebController.Kpi> kpis = SchoolWebController.statusKpis(counts, UNFILTERED);

        assertThat(kpis).hasSize(SchoolStatus.values().length + 1);
        SchoolWebController.Kpi total = kpis.get(0);
        assertThat(total.key()).isEqualTo("total");
        assertThat(total.value()).isEqualTo(expectedTotal);
        assertThat(total.hint()).isEqualTo("All statuses");
        assertThat(kpis.subList(1, kpis.size()).stream().mapToLong(SchoolWebController.Kpi::value).sum())
                .isEqualTo(total.value());
        for (SchoolStatus status : SchoolStatus.values()) {
            String key = status.name().toLowerCase(Locale.ROOT);
            assertThat(kpis).filteredOn(k -> k.key().equals(key)).singleElement().satisfies(k -> {
                assertThat(k.value()).as(key).isEqualTo(counts.get(status));
                assertThat(k.href()).as(key).isEqualTo("/app/schools?status=" + status.name());
            });
        }
    }

    @Test
    @DisplayName("Archived, pending and verified schools are counted in Total and have their own cards")
    void archivedPendingVerifiedNotHidden() {
        Map<SchoolStatus, Long> counts = Map.of(SchoolStatus.ARCHIVED, 3L, SchoolStatus.PENDING, 2L,
                SchoolStatus.VERIFIED, 1L);
        List<SchoolWebController.Kpi> kpis = SchoolWebController.statusKpis(counts, UNFILTERED);
        assertThat(kpis.get(0).value()).isEqualTo(6L);
        assertThat(kpis).extracting(SchoolWebController.Kpi::key)
                .contains("archived", "pending", "verified", "draft", "active", "suspended", "deactivated");
    }

    @Test
    @DisplayName("No schools: every card is zero; Total is selected only on the unfiltered list")
    void emptyAndSelection() {
        List<SchoolWebController.Kpi> kpis = SchoolWebController.statusKpis(Map.of(), UNFILTERED);
        assertThat(kpis).extracting(SchoolWebController.Kpi::value).containsOnly(0L);
        assertThat(kpis.get(0).selected()).isTrue();

        SchoolListQuery archivedOnly = SchoolListQuery.parse(null, "ARCHIVED", null, null, null, null, null);
        assertThat(SchoolWebController.statusKpis(Map.of(), archivedOnly))
                .filteredOn(SchoolWebController.Kpi::selected).extracting(SchoolWebController.Kpi::key)
                .containsExactly("archived");
    }
}
