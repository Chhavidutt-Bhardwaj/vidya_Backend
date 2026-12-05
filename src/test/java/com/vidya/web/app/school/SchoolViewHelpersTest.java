package com.vidya.web.app.school;

import com.vidya.master.school.entity.SchoolBoard;
import com.vidya.master.school.entity.SchoolStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class SchoolViewHelpersTest {

    @Test
    void labelsAreReadableAndKeepAcronyms() {
        assertThat(Labels.of("SENIOR_SECONDARY")).isEqualTo("Senior secondary");
        assertThat(Labels.of("FIRE_SAFETY_NOC")).isEqualTo("Fire safety NOC");
        assertThat(Labels.of("CBSE")).isEqualTo("CBSE");
        assertThat(Labels.of(" ")).isNull();
        assertThat(new SchoolViewHelper().initials("Delhi Heritage Public School")).isEqualTo("DH");
        assertThat(new SchoolViewHelper().initials("  ")).isEqualTo("?");
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "JaVaScRiPt:alert(1)", " javascript:alert(1)", "data:text/html,x",
            "vbscript:x", "/relative/path", "//evil.test/x", "file:///etc/passwd", "https://", "http:/x", "ftp://x.test/a"})
    void unsafeUrlsAreNeverLinkable(String url) {
        assertThat(SafeUrls.linkable(url)).isNull();
    }

    @Test
    void httpAndHttpsUrlsAreLinkable() {
        assertThat(SafeUrls.linkable("https://files.vidya.test/a.pdf")).isEqualTo("https://files.vidya.test/a.pdf");
        assertThat(SafeUrls.linkable("HTTP://Example.org/x")).isEqualTo("HTTP://Example.org/x");
    }

    @Test
    void listQueryWhitelistsAndBounds() {
        SchoolListQuery q = SchoolListQuery.parse("  a'b%  ", "active", "cbse", "schoolName); drop", "DESC", -1, 999);
        assertThat(q.q()).isEqualTo("a'b%");
        assertThat(q.status()).isEqualTo(SchoolStatus.ACTIVE);
        assertThat(q.board()).isEqualTo(SchoolBoard.CBSE);
        assertThat(q.sort()).isEqualTo("name");
        assertThat(q.dir()).isEqualTo("desc");
        assertThat(q.page()).isZero();
        assertThat(q.size()).isEqualTo(20);
        assertThat(SchoolListQuery.parse("x".repeat(500), null, null, null, null, null, null).q()).hasSize(100);
        assertThat(q.pageUrl(2)).isEqualTo("/app/schools?q=a'b%25&status=ACTIVE&board=CBSE&sort=name&dir=desc&page=2");
        assertThat(SchoolListQuery.parse(null, null, null, null, null, null, null).pageUrl(0)).isEqualTo("/app/schools");
    }
}
