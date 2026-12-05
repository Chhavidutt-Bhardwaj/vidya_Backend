package com.vidya.web.layout;

import com.vidya.security.access.AccessScope;
import com.vidya.security.user.PlatformUserDetails;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The web UI's sidebar menu, filtered for the signed-in user.
 *
 * <p>Each entry names the <strong>database permission</strong> that unlocks it. Visibility is decided
 * on the server from {@link PlatformUserDetails#hasPermission}, the same DB-resolved access the
 * backend uses for authorization (roles, per-user overrides and feature gating included). Nothing here
 * checks role names, and nothing comes from the browser. Hiding a menu entry is only a convenience:
 * every page and API still enforces its own authorization.
 *
 * <p>Entries without a {@code href} are modules whose web screens do not exist yet. They are shown
 * (to permitted users only) as disabled "Soon" items; no route is invented for them. When a module's
 * screen is built, set its {@code href}.
 */
@Component
public class WebNavigation {

    /** Key of the always-present home entry ({@code /app}). */
    public static final String HOME = "home";

    private static final Set<AccessScope> SCHOOL_ACCOUNTS = EnumSet.of(AccessScope.SCHOOL);
    private static final Set<AccessScope> PLATFORM_ACCOUNTS = EnumSet.of(AccessScope.PLATFORM);
    private static final Set<AccessScope> COMMUNITY_ACCOUNTS = EnumSet.of(AccessScope.PLATFORM, AccessScope.COMMUNITY);

    /**
     * One menu entry.
     *
     * @param permission database permission code required to see it; {@code null} = every signed-in user
     * @param scopes     account types (workspaces) the module belongs to
     * @param href       page path, or {@code null} while the module's screen is not built yet
     */
    public record Item(String key, String label, String icon, String permission, Set<AccessScope> scopes, String href) {
        public boolean available() {
            return href != null;
        }
    }

    public record Section(String title, List<Item> items) {
    }

    private static final List<Section> MENU = List.of(
            new Section("Overview", List.of(
                    // /app is open to every signed-in user (the web chain requires only authentication).
                    new Item(HOME, "Home", "home", null, EnumSet.allOf(AccessScope.class), "/app"))),
            new Section("School", List.of(
                    new Item("school", "School profile", "building", "SCHOOL_READ", SCHOOL_ACCOUNTS, null),
                    new Item("students", "Students", "users", "STUDENT_READ", SCHOOL_ACCOUNTS, null),
                    new Item("staff", "Staff", "id-card", "STAFF_READ", SCHOOL_ACCOUNTS, null),
                    new Item("attendance", "Attendance", "calendar-check", "ATTENDANCE_READ", SCHOOL_ACCOUNTS, null),
                    new Item("exams", "Examinations", "clipboard", "EXAM_READ", SCHOOL_ACCOUNTS, null),
                    new Item("fees", "Fees", "wallet", "FEE_READ", SCHOOL_ACCOUNTS, null))),
            // Platform administration. Permissions are the existing database permission codes that the
            // matching backend module already checks; modules without a web screen yet have href null and
            // render as disabled "Soon" entries (no route is invented for them).
            new Section("Platform", List.of(
                    new Item("schools", "Schools", "building", "SCHOOL_READ", PLATFORM_ACCOUNTS, "/app/schools"),
                    new Item("onboarding", "Onboarding", "user-plus", "ONBOARDING_READ", PLATFORM_ACCOUNTS, "/app/onboarding"),
                    new Item("users", "Platform users", "users", "USER_READ", PLATFORM_ACCOUNTS, "/app/users"),
                    new Item("access", "Roles & access", "shield", "ACCESS_CONTROL_READ", PLATFORM_ACCOUNTS, "/app/access"),
                    new Item("subscriptions", "Plans", "package", "SUBSCRIPTION_MANAGE", PLATFORM_ACCOUNTS, "/app/plans"),
                    new Item("school-subscriptions", "School subscriptions", "credit-card", "SUBSCRIPTION_READ", PLATFORM_ACCOUNTS, "/app/subscriptions"),
                    new Item("payments", "Payments", "wallet", "PAYMENT_READ", PLATFORM_ACCOUNTS, "/app/payments"))),
            new Section("Partners", List.of(
                    new Item("community", "Partner network", "network", "COMMUNITY_READ", COMMUNITY_ACCOUNTS, null),
                    new Item("hub", "Regional hubs", "map-pin", "COMMUNITY_READ", PLATFORM_ACCOUNTS, null))),
            new Section("Operations", List.of(
                    new Item("support", "Support", "help", "DASHBOARD_READ", PLATFORM_ACCOUNTS, null),
                    new Item("workflow", "Workflow", "flow", "ONBOARDING_READ", PLATFORM_ACCOUNTS, null),
                    new Item("analytics", "Analytics & reports", "bar-chart", "DASHBOARD_READ", PLATFORM_ACCOUNTS, null),
                    new Item("audit", "Audit logs", "file-text", "AUDIT_READ", PLATFORM_ACCOUNTS, null),
                    new Item("settings", "Settings", "settings", "ACCESS_CONTROL_MANAGE", PLATFORM_ACCOUNTS, null))));

    /** Every entry, unfiltered (for tests and documentation). */
    public List<Section> all() {
        return MENU;
    }

    /**
     * The sections and entries this user may see: the account's workspace must match the module, and
     * the user must hold the entry's permission. Sections left empty are dropped.
     */
    public List<Section> visibleFor(PlatformUserDetails user) {
        if (user == null) {
            return List.of();
        }
        AccessScope scope = user.getScope();
        List<Section> visible = new ArrayList<>();
        for (Section section : MENU) {
            List<Item> items = section.items().stream()
                    .filter(item -> item.scopes().contains(scope))
                    .filter(item -> item.permission() == null || user.hasPermission(item.permission()))
                    .toList();
            if (!items.isEmpty()) {
                visible.add(new Section(section.title(), items));
            }
        }
        return List.copyOf(visible);
    }
}
