package com.vidya.security.repository;

import com.vidya.security.entity.PlatformUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Master-database queries used only by {@code com.vidya.security.init.SuperUserDataInitializer}:
 * the default-credential check and the one-time Super Admin bootstrap. Read-only, apart from
 * taking a lock.
 */
@Repository
public class SuperAdminBootstrapQueries {

    /** Key for {@code pg_advisory_xact_lock}: serialises bootstraps across servers. */
    public static final long BOOTSTRAP_LOCK_KEY = 0x5649445941424F4FL;

    @PersistenceContext(unitName = "master")
    private EntityManager entityManager;

    /**
     * Blocks until no other server is bootstrapping. Must run inside a master transaction; the lock
     * is released automatically when that transaction ends.
     */
    public void lockBootstrap() {
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:key)")
                .setParameter("key", BOOTSTRAP_LOCK_KEY)
                .getSingleResult();
    }

    /**
     * Counts accounts, of ANY status, that are or can become full super users, other than the given
     * seeded accounts. Mirrors {@code EffectiveAccessService.resolve}:
     * <ol>
     *   <li>{@code platform_role = 'PLATFORM_SUPER_ADMIN'} (always counted, even if its role row was
     *       deactivated);</li>
     *   <li>an account type whose own global role is active and grants all permissions;</li>
     *   <li>an effective assignment of an active grant-all role: assignment active and inside its
     *       validity window, assignment school empty or equal to the user's school, and a
     *       PLATFORM-scoped account type (grant-all roles are global PLATFORM roles, enforced by
     *       {@code chk_access_role_grants_all}, and only PLATFORM accounts may hold them).</li>
     * </ol>
     * Status is ignored on purpose (fail closed): a suspended super user can be reactivated by
     * another admin, so it still means "this database already has an administrator".
     *
     * @param excludedSeedAccounts seeded account id → its seeded email; a row is excluded only when
     *                             BOTH still match, so a renamed seed account counts as a real one
     * @param platformScopeRoles   account types with PLATFORM scope
     */
    public long countEffectiveSuperUsersExcluding(Map<UUID, String> excludedSeedAccounts,
                                                  Collection<String> platformScopeRoles) {
        StringBuilder exclusion = new StringBuilder();
        List<Object[]> params = new ArrayList<>();
        int i = 0;
        for (Map.Entry<UUID, String> seed : excludedSeedAccounts.entrySet()) {
            exclusion.append(" AND NOT (u.id = :sid").append(i).append(" AND LOWER(u.email) = :semail").append(i).append(")");
            params.add(new Object[]{"sid" + i, seed.getKey()});
            params.add(new Object[]{"semail" + i, seed.getValue()});
            i++;
        }
        String sql = """
                SELECT COUNT(DISTINCT u.id) FROM platform_user u
                WHERE (
                       u.platform_role = 'PLATFORM_SUPER_ADMIN'
                    OR EXISTS (SELECT 1 FROM access_role r
                               WHERE r.school_id IS NULL AND r.is_active AND r.grants_all_permissions
                                 AND r.role_code = u.platform_role)
                    OR (u.platform_role IN (:platformRoles) AND EXISTS (
                               SELECT 1 FROM user_role_assignment a
                               JOIN access_role r ON r.id = a.role_id
                               WHERE a.user_id = u.id
                                 AND a.is_active AND r.is_active AND r.grants_all_permissions
                                 AND (a.valid_from IS NULL OR a.valid_from <= NOW())
                                 AND (a.valid_until IS NULL OR a.valid_until > NOW())
                                 AND (a.school_id IS NULL OR a.school_id = u.school_id)))
                )""" + exclusion;
        var query = entityManager.createNativeQuery(sql).setParameter("platformRoles", platformScopeRoles);
        for (Object[] p : params) {
            query.setParameter((String) p[0], p[1]);
        }
        return ((Number) query.getSingleResult()).longValue();
    }

    /**
     * Accounts to check for published credentials: the seeded rows by id (so renaming them does not
     * hide them), the seeded emails, and every account whose hash equals a published hash.
     */
    public List<PlatformUser> findCredentialCheckCandidates(Collection<UUID> seedIds,
                                                            Collection<String> seedEmailsLowerCase,
                                                            Collection<String> publishedHashes) {
        String jpql = "SELECT u FROM PlatformUser u WHERE u.id IN :ids OR LOWER(u.email) IN :emails"
                + (publishedHashes.isEmpty() ? "" : " OR u.passwordHash IN :hashes")
                + " ORDER BY u.email";
        var query = entityManager.createQuery(jpql, PlatformUser.class)
                .setParameter("ids", seedIds)
                .setParameter("emails", seedEmailsLowerCase);
        if (!publishedHashes.isEmpty()) {
            query.setParameter("hashes", publishedHashes);
        }
        return query.getResultList();
    }
}
