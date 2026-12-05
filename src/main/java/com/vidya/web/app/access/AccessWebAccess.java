package com.vidya.web.app.access;

import com.vidya.security.accessmanagement.AccessManagementAccess;

/** Page authorization of Access Management: the same rules as the service (permission + platform account). */
public final class AccessWebAccess {

    public static final String READ = AccessManagementAccess.READ;
    public static final String MANAGE = AccessManagementAccess.MANAGE;

    private AccessWebAccess() {
    }
}
