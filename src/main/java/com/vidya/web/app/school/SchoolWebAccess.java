package com.vidya.web.app.school;

import com.vidya.master.school.security.SchoolAccess;

/**
 * {@code @PreAuthorize} rules for the platform School Management pages ({@code /app/schools/**}).
 *
 * <p>These pages are platform-wide (any school, by code), so every rule is a platform-account rule from
 * {@link SchoolAccess}, the same rules the services enforce. The platform check matters: SCHOOL_READ and
 * SCHOOL_UPDATE are also held by school roles (e.g. SCHOOL_OWNER, PRINCIPAL), who must never see other
 * schools. The services check again on every call, so these rules are a first gate, not the only one.
 */
public final class SchoolWebAccess {

    /** List, detail and every read-only tab. */
    public static final String READ = SchoolAccess.READ_ALL;

    /** Core details, branches, contacts, addresses and boards. */
    public static final String UPDATE = SchoolAccess.UPDATE_ANY;

    /** Status changes also suspend or restore the school's tenant. */
    public static final String STATUS = SchoolAccess.CHANGE_STATUS;

    /** Document verification and rejection. */
    public static final String VERIFY = SchoolAccess.VERIFY_DOCUMENTS;

    private SchoolWebAccess() {
    }
}
