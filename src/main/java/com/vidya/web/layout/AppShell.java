package com.vidya.web.layout;

import com.vidya.security.access.AccessScope;
import com.vidya.security.entity.PlatformRole;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Everything the shared layout (sidebar, top bar, profile menu) shows about the signed-in user.
 * Built on the server for each page by {@link AppShellAdvice}; contains no tokens or secrets.
 *
 * @param workspaceName  the school's name for school accounts, otherwise the workspace type
 * @param workspaceType  e.g. "School Workspace" or "Platform Administration"
 * @param navigation     menu sections this user may see (already permission-filtered)
 */
public record AppShell(String displayName,
                       String initials,
                       String email,
                       String roleLabel,
                       String workspaceName,
                       String workspaceType,
                       List<WebNavigation.Section> navigation) {

    /** {@code SCHOOL_ADMIN} becomes "School Admin". */
    public static String roleLabel(PlatformRole role) {
        if (role == null) {
            return "User";
        }
        return Arrays.stream(role.name().split("_"))
                .map(word -> word.charAt(0) + word.substring(1).toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(" "));
    }

    public static String workspaceType(AccessScope scope) {
        if (scope == null) {
            return "Vidya";
        }
        return switch (scope) {
            case PLATFORM -> "Platform Administration";
            case COMMUNITY -> "Partner Network";
            case SCHOOL -> "School Workspace";
            case SCHOOL_PORTAL -> "Parent & Student Portal";
        };
    }

    /** "Asha Rao" becomes "AR"; falls back to the email's first letter. */
    public static String initials(String fullName, String email) {
        if (fullName != null && !fullName.isBlank()) {
            String letters = Arrays.stream(fullName.trim().split("\\s+"))
                    .filter(w -> !w.isEmpty())
                    .limit(2)
                    .map(w -> w.substring(0, 1).toUpperCase(Locale.ROOT))
                    .collect(Collectors.joining());
            if (!letters.isEmpty()) {
                return letters;
            }
        }
        return email != null && !email.isEmpty() ? email.substring(0, 1).toUpperCase(Locale.ROOT) : "?";
    }
}
