package com.vidya.security.usermanagement;

import com.vidya.security.access.PlatformAccountRule;
import com.vidya.security.entity.PlatformRole;
import com.vidya.security.entity.UserStatus;
import com.vidya.web.app.users.UserListQuery;
import com.vidya.web.app.users.UserWebController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 3.5: account action rules, directory query parsing and the authorization of every entry point. */
class UserManagementRulesTest {

    private static AccountAction.Facts f(UserStatus s, boolean locked) {
        return new AccountAction.Facts(s, locked);
    }

    @Test
    @DisplayName("Account actions follow the lifecycle: no arbitrary transitions")
    void accountActions() {
        assertThat(AccountAction.applicable(f(UserStatus.ACTIVE, false)))
                .containsExactly(AccountAction.DEACTIVATE, AccountAction.SUSPEND, AccountAction.LOCK);
        assertThat(AccountAction.applicable(f(UserStatus.ACTIVE, true)))
                .containsExactly(AccountAction.DEACTIVATE, AccountAction.SUSPEND, AccountAction.UNLOCK);
        assertThat(AccountAction.applicable(f(UserStatus.INACTIVE, false)))
                .containsExactly(AccountAction.ACTIVATE, AccountAction.SUSPEND);
        assertThat(AccountAction.applicable(f(UserStatus.SUSPENDED, false)))
                .containsExactly(AccountAction.ACTIVATE, AccountAction.DEACTIVATE);
        assertThat(AccountAction.applicable(f(UserStatus.DELETED, false))).isEmpty();
        assertThat(AccountAction.applicable(f(UserStatus.DELETED, true))).isEmpty();
        assertThat(AccountAction.ACTIVATE.removesAccess()).isFalse();
        assertThat(AccountAction.UNLOCK.removesAccess()).isFalse();
        assertThat(List.of(AccountAction.DEACTIVATE, AccountAction.SUSPEND, AccountAction.LOCK))
                .allMatch(AccountAction::removesAccess);
        assertThat(AccountAction.ACTIVATE.targetStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(AccountAction.SUSPEND.targetStatus()).isEqualTo(UserStatus.SUSPENDED);
    }

    @Test
    @DisplayName("Directory query: defaults, whitelisted sorts and sizes, school types and bad values ignored")
    void listQuery() {
        UserListQuery d = UserListQuery.parse(null, null, null, null, null, null, null, null, null);
        assertThat(d.filtered()).isFalse();
        Pageable p = d.pageable();
        assertThat(p.getPageSize()).isEqualTo(20);
        assertThat(p.getSort().getOrderFor("createdAt").isDescending()).isTrue();
        assertThat(p.getSort().getOrderFor("userCode")).isNotNull();

        UserListQuery q = UserListQuery.parse("  Asha  ", "community_admin", "suspended", "PLATFORM_ADMIN", "locked",
                "name", "asc", 2, 50);
        assertThat(q.filtered()).isTrue();
        assertThat(q.criteria().search()).isEqualTo("Asha");
        assertThat(q.criteria().accountTypes()).containsExactly(PlatformRole.COMMUNITY_ADMIN);
        assertThat(q.criteria().statuses()).containsExactly(UserStatus.SUSPENDED);
        assertThat(q.criteria().lock()).isEqualTo(UserManagementViews.LockFilter.LOCKED);
        assertThat(q.pageable().getPageNumber()).isEqualTo(2);
        assertThat(q.pageable().getSort().getOrderFor("firstName").isAscending()).isTrue();
        assertThat(q.url("name", "asc", 3)).startsWith("/app/users?").contains("page=3").contains("q=Asha");

        UserListQuery bad = UserListQuery.parse("x".repeat(500), "PRINCIPAL", "NOPE", "bad role'", "maybe",
                "passwordHash", "sideways", -4, 1000);
        assertThat(bad.criteria().accountTypes()).isEmpty();
        assertThat(bad.criteria().statuses()).isEmpty();
        assertThat(bad.criteria().roleCode()).isNull();
        assertThat(bad.criteria().lock()).isEqualTo(UserManagementViews.LockFilter.ANY);
        assertThat(bad.criteria().search()).hasSizeLessThanOrEqualTo(100);
        assertThat(bad.pageable().getPageNumber()).isZero();
        assertThat(bad.pageable().getPageSize()).isEqualTo(20);
        assertThat(bad.pageable().getSort().getOrderFor("passwordHash")).isNull();
    }

    @Test
    @DisplayName("Every service method and every page handler requires a database permission and a platform account")
    void everyEntryPointAuthorized() {
        for (Method m : PlatformUserManagementService.class.getDeclaredMethods()) {
            PreAuthorize rule = m.getAnnotation(PreAuthorize.class);
            assertThat(rule).as(m.getName()).isNotNull();
            assertThat(rule.value()).as(m.getName()).contains("hasAuthority('USER_READ')").contains(PlatformAccountRule.PLATFORM_ACCOUNT);
        }
        List<Method> handlers = Arrays.stream(UserWebController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(GetMapping.class) || m.isAnnotationPresent(PostMapping.class)).toList();
        assertThat(handlers).hasSizeGreaterThanOrEqualTo(11);
        for (Method m : handlers) {
            PreAuthorize rule = m.getAnnotation(PreAuthorize.class);
            assertThat(rule).as(m.getName()).isNotNull();
            assertThat(rule.value()).as(m.getName()).contains(PlatformAccountRule.PLATFORM_ACCOUNT);
            if (m.isAnnotationPresent(PostMapping.class)) {
                assertThat(rule.value()).as(m.getName()).isNotEqualTo(UserManagementAccess.READ);
            }
        }
    }

    @Test
    @DisplayName("Managed and creatable account types: platform and community only; school types never")
    void types() {
        assertThat(UserManagementViews.MANAGED_TYPES).allMatch(t -> !t.getScope().isSchoolBound());
        assertThat(UserManagementViews.MANAGED_TYPES).doesNotContain(PlatformRole.SCHOOL_OWNER, PlatformRole.PRINCIPAL,
                PlatformRole.TEACHER, PlatformRole.PARENT, PlatformRole.STUDENT);
        assertThat(UserManagementViews.CREATABLE_TYPES).containsExactlyInAnyOrder(PlatformRole.PLATFORM_STAFF,
                PlatformRole.PLATFORM_ADMIN, PlatformRole.PLATFORM_SUPER_ADMIN);
    }
}
