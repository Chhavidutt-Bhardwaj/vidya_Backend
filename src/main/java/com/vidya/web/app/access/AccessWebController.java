package com.vidya.web.app.access;

import com.vidya.common.exception.BusinessException;
import com.vidya.common.exception.DuplicateResourceException;
import com.vidya.common.exception.InvalidStateTransitionException;
import com.vidya.common.exception.ResourceNotFoundException;
import com.vidya.security.access.AccessScope;
import com.vidya.security.access.entity.AccessPermission;
import com.vidya.security.access.entity.UserPermissionOverride;
import com.vidya.security.access.service.AccessExplanation;
import com.vidya.security.accessmanagement.AccessManagementViews;
import com.vidya.security.accessmanagement.PlatformAccessManagementService;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.usermanagement.UserManagementViews;
import com.vidya.web.app.school.SchoolViewHelper;
import com.vidya.web.app.users.UserViewHelper;
import com.vidya.web.error.WebPageNotFoundException;
import com.vidya.web.layout.WebPage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Platform Access Management pages ({@code /app/access}): overview, role directory and role pages, the
 * permission catalogue (read-only), user role assignments and permission overrides, the override list and
 * effective-access inspection.
 *
 * <p>Every handler is authorized ({@link AccessWebAccess}: platform account + database permission) and the
 * service authorizes again and applies every rule. Roles and accounts are addressed by code and loaded on
 * the server; ids in forms (permission, role, assignment, override) are only targets that the service checks
 * belong to that role or account. Every form posts with CSRF protection and redirects back.
 */
@Slf4j
@Controller
@RequestMapping(AccessWebController.PATH)
@RequiredArgsConstructor
public class AccessWebController {

    public static final String PATH = "/app/access";
    public static final String NAV_KEY = "access";

    private static final Pattern ROLE_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,49}$");
    private static final Pattern USER_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,49}$");
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private static final Map<String, List<String>> ROLE_SORTS = Map.of(
            "name", List.of("name", "code"), "code", List.of("code"), "scope", List.of("scope", "code"),
            "status", List.of("active", "code"));
    private static final Map<String, List<String>> PERMISSION_SORTS = Map.of(
            "module", List.of("moduleCode", "code"), "code", List.of("code"), "name", List.of("name", "code"),
            "scope", List.of("scope", "code"));
    private static final Map<String, List<String>> USER_SORTS = Map.of(
            "name", List.of("firstName", "lastName", "userCode"), "email", List.of("email", "userCode"),
            "created", List.of("createdAt", "userCode"));
    private static final Map<String, List<String>> OVERRIDE_SORTS = Map.of(
            "created", List.of("createdAt", "id"), "permission", List.of("permission.code", "id"),
            "expires", List.of("validUntil", "id"));

    private final PlatformAccessManagementService access;
    private final SchoolViewHelper viewHelper;
    private final UserViewHelper userViewHelper;
    private final AccessViewHelper accessViewHelper;

    @ModelAttribute("vh")
    public SchoolViewHelper vh() {
        return viewHelper;
    }

    @ModelAttribute("uv")
    public UserViewHelper uv() {
        return userViewHelper;
    }

    @ModelAttribute("av")
    public AccessViewHelper av() {
        return accessViewHelper;
    }

    /** Whether to show change controls; every change is authorized again by the handler and the service. */
    @ModelAttribute("canManage")
    public boolean canManage(org.springframework.security.core.Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "ACCESS_CONTROL_MANAGE".equals(a.getAuthority()));
    }

    // ============================== overview ==============================

    @GetMapping
    @PreAuthorize(AccessWebAccess.READ)
    public String overview(Model model) {
        AccessManagementViews.Overview overview = null;
        try {
            overview = access.overview();
        } catch (DataAccessException ex) {
            log.error("Access overview could not be loaded", ex);
        }
        model.addAttribute("overview", overview);
        model.addAttribute("page", new WebPage("Platform", "Roles & access",
                "Roles, permissions, assignments and overrides across the platform.", NAV_KEY,
                List.of(new WebPage.Crumb("Roles & access", null))));
        return "app/access/overview";
    }

    // ============================== roles ==============================

    @GetMapping("/roles")
    @PreAuthorize(AccessWebAccess.READ)
    public String roles(@RequestParam(required = false) String q, @RequestParam(required = false) String scope,
                        @RequestParam(required = false) String status, @RequestParam(required = false) String sort,
                        @RequestParam(required = false) String dir, @RequestParam(required = false) Integer page,
                        @RequestParam(required = false) Integer size, Model model) {
        AccessScope s = parseEnum(AccessScope.class, scope);
        Boolean active = "ACTIVE".equalsIgnoreCase(status) ? Boolean.TRUE : "INACTIVE".equalsIgnoreCase(status) ? Boolean.FALSE : null;
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        filters.put("scope", s == null ? null : s.name());
        filters.put("status", active == null ? null : (active ? "ACTIVE" : "INACTIVE"));
        AccessListQuery query = AccessListQuery.of(PATH + "/roles", q, filters, ROLE_SORTS, "name", "asc", sort, dir, page, size);
        Page<AccessManagementViews.RoleRow> rows = null;
        try {
            rows = access.roles(new AccessManagementViews.RoleCriteria(query.q(), s, active), query.pageable());
        } catch (DataAccessException ex) {
            log.error("Role directory could not be loaded", ex);
        }
        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("scopes", AccessScope.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("page", page("Roles", "Platform and school roles, their permissions and holders.",
                crumb("Roles", null)));
        return "app/access/roles";
    }

    @GetMapping("/roles/new")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String newRole(Model model) {
        return roleForm(model, new RoleForm(null, null, null, null), null);
    }

    @PostMapping("/roles")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String createRole(@RequestParam(required = false) String code, @RequestParam(required = false) String name,
                             @RequestParam(required = false) String description, @RequestParam(required = false) String scope,
                             Model model, RedirectAttributes redirect) {
        RoleForm form = new RoleForm(code, name, description, scope);
        AccessScope s = parseEnum(AccessScope.class, scope);
        if (s == null || !AccessManagementViews.CREATABLE_ROLE_SCOPES.contains(s)) {
            return roleForm(model, form, "Choose a platform or community scope.");
        }
        try {
            String created = access.createRole(new AccessManagementViews.RoleCommand(code, name, description, s));
            redirect.addFlashAttribute("flashSuccess", "Role created. Add its permissions below.");
            return "redirect:" + rolePath(created);
        } catch (DuplicateResourceException ex) {
            return roleForm(model, form, "A role with this code already exists.");
        } catch (BusinessException ex) {
            return roleForm(model, form, safe(ex.getMessage()));
        } catch (AccessDeniedException ex) {
            if (ex instanceof AuthorizationDeniedException) {
                throw ex;
            }
            return roleForm(model, form, safe(ex.getMessage()));
        } catch (DataIntegrityViolationException ex) {
            return roleForm(model, form, "The role could not be saved. The code may already be in use.");
        }
    }

    /** Values echoed back into the role form after a validation error. */
    public record RoleForm(String code, String name, String description, String scope) {
    }

    private String roleForm(Model model, RoleForm form, String error) {
        model.addAttribute("form", form);
        model.addAttribute("formError", error);
        model.addAttribute("scopes", AccessManagementViews.CREATABLE_ROLE_SCOPES);
        model.addAttribute("page", page("New role", "Creates an active role without permissions; add them next.",
                crumb("Roles", PATH + "/roles"), crumb("New role", null)));
        return "app/access/role-new";
    }

    @GetMapping("/roles/{code}")
    @PreAuthorize(AccessWebAccess.READ)
    public String role(@PathVariable String code, @RequestParam(required = false) Integer page, Model model) {
        AccessManagementViews.RoleDetail r = loadRole(code);
        int p = page == null || page < 0 ? 0 : Math.min(page, 10_000);
        model.addAttribute("r", r);
        model.addAttribute("holders", r.schoolRole() ? null : access.roleHolders(r.id(), PageRequest.of(p, 20,
                org.springframework.data.domain.Sort.by("firstName", "lastName", "userCode"))));
        model.addAttribute("holdersBase", rolePath(r.code()));
        model.addAttribute("page", page(r.name(), r.code(), crumb("Roles", PATH + "/roles"), crumb(r.name(), null)));
        return "app/access/role";
    }

    @PostMapping("/roles/{code}/edit")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String editRole(@PathVariable String code, @RequestParam(required = false) String name,
                           @RequestParam(required = false) String description, @RequestParam(required = false) Long version,
                           RedirectAttributes redirect) {
        AccessManagementViews.RoleDetail r = loadRole(code);
        return run(rolePath(r.code()), redirect, () -> {
            access.renameRole(r.id(), name, description, version == null ? -1 : version);
            return "Role details saved.";
        });
    }

    @PostMapping("/roles/{code}/status")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String roleStatus(@PathVariable String code, @RequestParam(required = false) String active,
                             @RequestParam(required = false) Long version, RedirectAttributes redirect) {
        AccessManagementViews.RoleDetail r = loadRole(code);
        if (!"true".equals(active) && !"false".equals(active)) {
            redirect.addFlashAttribute("flashError", "Choose activate or deactivate.");
            return "redirect:" + rolePath(r.code());
        }
        boolean on = Boolean.parseBoolean(active);
        return run(rolePath(r.code()), redirect, () -> {
            access.setRoleActive(r.id(), on, version == null ? -1 : version);
            return on ? "Role activated." : "Role deactivated. Its holders lose its permissions at once.";
        });
    }

    @PostMapping("/roles/{code}/permissions")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String addPermissions(@PathVariable String code,
                                 @RequestParam(name = "permissionId", required = false) List<String> permissionIds,
                                 RedirectAttributes redirect) {
        AccessManagementViews.RoleDetail r = loadRole(code);
        Set<UUID> ids = new LinkedHashSet<>();
        if (permissionIds != null) {
            for (String id : permissionIds.subList(0, Math.min(permissionIds.size(), 300))) {
                UUID u = parseUuid(id);
                if (u == null) {
                    redirect.addFlashAttribute("flashError", "One of the chosen permissions was not recognised.");
                    return "redirect:" + rolePath(r.code());
                }
                ids.add(u);
            }
        }
        if (ids.isEmpty()) {
            redirect.addFlashAttribute("flashError", "Choose at least one permission.");
            return "redirect:" + rolePath(r.code());
        }
        return run(rolePath(r.code()), redirect, () -> access.addRolePermissions(r.id(), ids) + " permission(s) added.");
    }

    @PostMapping("/roles/{code}/permissions/{permissionId}/remove")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String removePermission(@PathVariable String code, @PathVariable String permissionId, RedirectAttributes redirect) {
        AccessManagementViews.RoleDetail r = loadRole(code);
        UUID id = parseUuid(permissionId);
        if (id == null) {
            redirect.addFlashAttribute("flashError", "That permission is not part of this role.");
            return "redirect:" + rolePath(r.code());
        }
        return run(rolePath(r.code()), redirect, () -> "Permission " + access.removeRolePermission(r.id(), id) + " removed.");
    }

    @PostMapping("/roles/{code}/delete")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String deleteRole(@PathVariable String code, RedirectAttributes redirect) {
        AccessManagementViews.RoleDetail r = loadRole(code);
        String result = run(rolePath(r.code()), redirect, () -> {
            access.deleteRole(r.id());
            return "Role " + r.name() + " deleted.";
        });
        return redirect.getFlashAttributes().containsKey("flashSuccess") ? "redirect:" + PATH + "/roles" : result;
    }

    // ============================== permission catalogue ==============================

    @GetMapping("/permissions")
    @PreAuthorize(AccessWebAccess.READ)
    public String permissions(@RequestParam(required = false) String q, @RequestParam(required = false) String module,
                              @RequestParam(required = false) String scope, @RequestParam(required = false) String sort,
                              @RequestParam(required = false) String dir, @RequestParam(required = false) Integer page,
                              @RequestParam(required = false) Integer size, Model model) {
        List<String> modules = List.of();
        try {
            modules = access.permissionModules();
        } catch (DataAccessException ex) {
            log.error("Permission modules could not be loaded", ex);
        }
        String m = module != null && modules.contains(module.strip()) ? module.strip() : null;
        AccessPermission.PermissionScope s = parseEnum(AccessPermission.PermissionScope.class, scope);
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        filters.put("module", m);
        filters.put("scope", s == null ? null : s.name());
        AccessListQuery query = AccessListQuery.of(PATH + "/permissions", q, filters, PERMISSION_SORTS, "module", "asc",
                sort, dir, page, size == null ? 50 : size);
        Page<AccessManagementViews.PermissionRow> rows = null;
        try {
            rows = access.permissions(new AccessManagementViews.PermissionCriteria(query.q(), m, s), query.pageable());
        } catch (DataAccessException ex) {
            log.error("Permission catalogue could not be loaded", ex);
        }
        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("groups", rows == null ? List.of() : group(rows.getContent()));
        model.addAttribute("modules", modules);
        model.addAttribute("scopes", AccessPermission.PermissionScope.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("page", page("Permission catalogue",
                "Every permission the platform checks, grouped by module. Permissions are defined by the platform and cannot be edited here.",
                crumb("Permissions", null)));
        return "app/access/permissions";
    }

    private static List<AccessManagementViews.PermissionGroup> group(List<AccessManagementViews.PermissionRow> rows) {
        Map<String, List<AccessManagementViews.PermissionRow>> byModule = new java.util.LinkedHashMap<>();
        rows.forEach(r -> byModule.computeIfAbsent(r.module(), k -> new ArrayList<>()).add(r));
        return byModule.entrySet().stream().map(e -> new AccessManagementViews.PermissionGroup(e.getKey(), e.getValue())).toList();
    }

    // ============================== users ==============================

    @GetMapping("/users")
    @PreAuthorize(AccessWebAccess.READ)
    public String users(@RequestParam(required = false) String q, @RequestParam(required = false) String type,
                        @RequestParam(required = false) String role, @RequestParam(required = false) String sort,
                        @RequestParam(required = false) String dir, @RequestParam(required = false) Integer page,
                        @RequestParam(required = false) Integer size, Model model) {
        PlatformRole t = parseEnum(PlatformRole.class, type);
        if (t != null && !UserManagementViews.MANAGED_TYPES.contains(t)) {
            t = null;
        }
        String r = role != null && ROLE_CODE.matcher(role.strip()).matches() ? role.strip() : null;
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        filters.put("type", t == null ? null : t.name());
        filters.put("role", r);
        AccessListQuery query = AccessListQuery.of(PATH + "/users", q, filters, USER_SORTS, "name", "asc", sort, dir, page, size);
        Page<UserManagementViews.UserRow> rows = null;
        try {
            rows = access.users(new UserManagementViews.SearchCriteria(query.q(), t == null ? Set.of() : Set.of(t), Set.of(), r,
                    UserManagementViews.LockFilter.ANY), query.pageable());
        } catch (DataAccessException ex) {
            log.error("Access user directory could not be loaded", ex);
        }
        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("types", UserManagementViews.MANAGED_TYPES.stream().sorted().toList());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("page", page("Role assignments", "Platform and community accounts with their roles and overrides.",
                crumb("Role assignments", null)));
        return "app/access/users";
    }

    @GetMapping("/users/{code}")
    @PreAuthorize(AccessWebAccess.READ)
    public String user(@PathVariable String code, Model model) {
        AccessManagementViews.UserAccess u = loadUser(code);
        model.addAttribute("u", u);
        model.addAttribute("today", LocalDate.now(ZONE).plusDays(1).toString());
        model.addAttribute("effects", UserPermissionOverride.Effect.values());
        model.addAttribute("page", page(u.user().fullName(), u.user().userCode(), crumb("Role assignments", PATH + "/users"),
                crumb(u.user().fullName(), null)));
        return "app/access/user";
    }

    @PostMapping("/users/{code}/roles")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String assignRole(@PathVariable String code, @RequestParam(required = false) String roleId,
                             @RequestParam(required = false) String validUntil, @RequestParam(required = false) String notes,
                             RedirectAttributes redirect) {
        AccessManagementViews.UserAccess u = loadUser(code);
        String back = userPath(u.user().userCode());
        UUID id = parseUuid(roleId);
        if (id == null) {
            redirect.addFlashAttribute("flashError", "Choose a role.");
            return "redirect:" + back;
        }
        Instant until;
        try {
            until = endOfDay(validUntil);
        } catch (DateTimeParseException ex) {
            redirect.addFlashAttribute("flashError", "Enter the end date as a calendar date.");
            return "redirect:" + back;
        }
        return run(back, redirect, () -> "Role " + access.assignRole(u.user().id(), id, until, notes) + " assigned.");
    }

    @PostMapping("/users/{code}/roles/{assignmentId}/revoke")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String revokeRole(@PathVariable String code, @PathVariable String assignmentId, RedirectAttributes redirect) {
        AccessManagementViews.UserAccess u = loadUser(code);
        String back = userPath(u.user().userCode());
        UUID id = parseUuid(assignmentId);
        if (id == null) {
            redirect.addFlashAttribute("flashError", "That role assignment was not found for this account.");
            return "redirect:" + back;
        }
        return run(back, redirect, () -> "Role " + access.revokeRole(u.user().id(), id) + " revoked.");
    }

    @PostMapping("/users/{code}/overrides")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String setOverride(@PathVariable String code, @RequestParam(required = false) String permissionId,
                              @RequestParam(required = false) String effect, @RequestParam(required = false) String reason,
                              @RequestParam(required = false) String validUntil, RedirectAttributes redirect) {
        AccessManagementViews.UserAccess u = loadUser(code);
        String back = userPath(u.user().userCode());
        UUID id = parseUuid(permissionId);
        UserPermissionOverride.Effect e = parseEnum(UserPermissionOverride.Effect.class, effect);
        if (id == null || e == null) {
            redirect.addFlashAttribute("flashError", "Choose a permission and GRANT or DENY.");
            return "redirect:" + back;
        }
        if (reason == null || reason.isBlank()) {
            redirect.addFlashAttribute("flashError", "Give a reason.");
            return "redirect:" + back;
        }
        Instant until;
        try {
            until = endOfDay(validUntil);
        } catch (DateTimeParseException ex) {
            redirect.addFlashAttribute("flashError", "Enter the end date as a calendar date.");
            return "redirect:" + back;
        }
        return run(back, redirect, () -> {
            String permission = access.setOverride(u.user().id(), id, e, reason, until);
            return (e == UserPermissionOverride.Effect.DENY ? "Permission " + permission + " denied." : "Permission " + permission + " granted.")
                    + " It applies from the account's next request.";
        });
    }

    @PostMapping("/users/{code}/overrides/{overrideId}/remove")
    @PreAuthorize(AccessWebAccess.MANAGE)
    public String removeOverride(@PathVariable String code, @PathVariable String overrideId, RedirectAttributes redirect) {
        AccessManagementViews.UserAccess u = loadUser(code);
        String back = userPath(u.user().userCode());
        UUID id = parseUuid(overrideId);
        if (id == null) {
            redirect.addFlashAttribute("flashError", "That override was not found for this account.");
            return "redirect:" + back;
        }
        return run(back, redirect, () -> "Override of " + access.removeOverride(u.user().id(), id) + " removed.");
    }

    @GetMapping("/users/{code}/effective")
    @PreAuthorize(AccessWebAccess.READ)
    public String effective(@PathVariable String code, @RequestParam(required = false) String show,
                            @RequestParam(required = false) String q, Model model) {
        if (code == null || !USER_CODE.matcher(code).matches()) {
            throw new WebPageNotFoundException();
        }
        AccessManagementViews.UserExplanation x = access.explain(code).orElseThrow(WebPageNotFoundException::new);
        String filter = "removed".equals(show) || "allowed".equals(show) ? show : "all";
        String search = q == null || q.isBlank() ? null : q.strip().toLowerCase(Locale.ROOT);
        if (search != null && search.length() > 100) {
            search = search.substring(0, 100);
        }
        String term = search;
        List<AccessExplanation.Line> lines = x.explanation().permissions().stream()
                .filter(l -> "all".equals(filter) || ("allowed".equals(filter) == l.allowed()))
                .filter(l -> term == null || l.code().toLowerCase(Locale.ROOT).contains(term)
                        || (l.name() != null && l.name().toLowerCase(Locale.ROOT).contains(term)))
                .toList();
        Map<String, List<AccessExplanation.Line>> byModule = new java.util.LinkedHashMap<>();
        lines.forEach(l -> byModule.computeIfAbsent(l.module(), k -> new ArrayList<>()).add(l));
        long allowed = x.explanation().permissions().stream().filter(AccessExplanation.Line::allowed).count();
        model.addAttribute("x", x);
        model.addAttribute("byModule", byModule);
        model.addAttribute("show", filter);
        model.addAttribute("q", term);
        model.addAttribute("allowedCount", allowed);
        model.addAttribute("removedCount", x.explanation().permissions().size() - allowed);
        model.addAttribute("page", page("Effective access", x.user().fullName() + " · " + x.user().userCode(),
                crumb("Role assignments", PATH + "/users"), crumb(x.user().fullName(), userPath(x.user().userCode())),
                crumb("Effective access", null)));
        return "app/access/effective";
    }

    // ============================== overrides ==============================

    @GetMapping("/overrides")
    @PreAuthorize(AccessWebAccess.READ)
    public String overrides(@RequestParam(required = false) String q, @RequestParam(required = false) String effect,
                            @RequestParam(required = false) String sort, @RequestParam(required = false) String dir,
                            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                            Model model) {
        UserPermissionOverride.Effect e = parseEnum(UserPermissionOverride.Effect.class, effect);
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        filters.put("effect", e == null ? null : e.name());
        AccessListQuery query = AccessListQuery.of(PATH + "/overrides", q, filters, OVERRIDE_SORTS, "created", "desc",
                sort, dir, page, size);
        Page<AccessManagementViews.OverrideView> rows = null;
        try {
            rows = access.overrides(new AccessManagementViews.OverrideCriteria(query.q(), e), query.pageable());
        } catch (DataAccessException ex) {
            log.error("Override list could not be loaded", ex);
        }
        model.addAttribute("query", query);
        model.addAttribute("rows", rows);
        model.addAttribute("effects", UserPermissionOverride.Effect.values());
        model.addAttribute("pageSizes", AccessListQuery.SIZES);
        model.addAttribute("page", page("Permission overrides",
                "Per-account GRANT and DENY overrides on platform and community accounts.", crumb("Overrides", null)));
        return "app/access/overrides";
    }

    // ============================== helpers ==============================

    private AccessManagementViews.RoleDetail loadRole(String code) {
        if (code == null || !ROLE_CODE.matcher(code).matches()) {
            throw new WebPageNotFoundException();
        }
        return access.role(code).orElseThrow(WebPageNotFoundException::new);
    }

    private AccessManagementViews.UserAccess loadUser(String code) {
        if (code == null || !USER_CODE.matcher(code).matches()) {
            throw new WebPageNotFoundException();
        }
        return access.user(code).orElseThrow(WebPageNotFoundException::new);
    }

    /** Runs a change and turns refusals into a message; programming errors still reach the error page. */
    private String run(String back, RedirectAttributes redirect, Supplier<String> action) {
        try {
            redirect.addFlashAttribute("flashSuccess", action.get());
        } catch (AuthorizationDeniedException ex) {
            throw ex; // a permission the handler did not cover: the 403 page
        } catch (AccessDeniedException ex) {
            redirect.addFlashAttribute("flashError", safe(ex.getMessage()));
        } catch (InvalidStateTransitionException ex) {
            redirect.addFlashAttribute("flashError", "That change no longer applies. The page shows the latest state.");
        } catch (ResourceNotFoundException ex) {
            redirect.addFlashAttribute("flashError", "That item was not found here. The page shows the latest state.");
        } catch (BusinessException | DuplicateResourceException ex) {
            redirect.addFlashAttribute("flashError", safe(ex.getMessage()));
        } catch (ConcurrencyFailureException ex) {
            log.info("Concurrent access-management change: {}", ex.getMessage());
            redirect.addFlashAttribute("flashError",
                    "Someone else changed this at the same time, so nothing was saved. Check the current state and try again.");
        } catch (DataIntegrityViolationException ex) {
            log.warn("Access-management change refused by the database: {}", ex.getMostSpecificCause().getMessage());
            redirect.addFlashAttribute("flashError", "The change could not be saved. Reload the page and try again.");
        }
        return "redirect:" + back;
    }

    private static Instant endOfDay(String date) {
        if (date == null || date.isBlank()) {
            return null;
        }
        return LocalDate.parse(date.strip()).plusDays(1).atStartOfDay(ZONE).toInstant();
    }

    private static String safe(String message) {
        return message == null || message.isBlank() || message.length() > 300 ? "The change could not be made." : message;
    }

    static String rolePath(String code) {
        return UriComponentsBuilder.fromPath(PATH).pathSegment("roles", code).encode().build().toUriString();
    }

    static String userPath(String code) {
        return UriComponentsBuilder.fromPath(PATH).pathSegment("users", code).encode().build().toUriString();
    }

    private static WebPage page(String title, String subtitle, WebPage.Crumb... crumbs) {
        List<WebPage.Crumb> all = new ArrayList<>();
        all.add(new WebPage.Crumb("Roles & access", PATH));
        all.addAll(List.of(crumbs));
        return new WebPage("Roles & access", title, subtitle, NAV_KEY, all);
    }

    private static WebPage.Crumb crumb(String label, String href) {
        return new WebPage.Crumb(label, href);
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
