package com.vidya.security.access.repository;

import com.vidya.security.access.entity.UserRoleAssignment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRoleAssignmentRepository extends JpaRepository<UserRoleAssignment, UUID> {

    @Query("SELECT a FROM UserRoleAssignment a JOIN FETCH a.role WHERE a.userId = :userId")
    List<UserRoleAssignment> findByUserIdWithRole(@Param("userId") UUID userId);

    @Query("SELECT a FROM UserRoleAssignment a JOIN FETCH a.role WHERE a.schoolId = :schoolId")
    List<UserRoleAssignment> findBySchoolIdWithRole(@Param("schoolId") UUID schoolId);

    Optional<UserRoleAssignment> findByUserIdAndRoleId(UUID userId, UUID roleId);

    /** Assignments (with role) of several users in one query: the user directory's role column. */
    @Query("SELECT a FROM UserRoleAssignment a JOIN FETCH a.role WHERE a.userId IN :userIds")
    List<UserRoleAssignment> findByUserIdInWithRole(@Param("userIds") java.util.Collection<UUID> userIds);

    @Query("SELECT DISTINCT a.userId FROM UserRoleAssignment a WHERE a.role.id = :roleId")
    List<UUID> findUserIdsByRoleId(@Param("roleId") UUID roleId);

    /** Rows [roleId, count] of active assignments of the given roles. */
    @Query("SELECT a.role.id, COUNT(a) FROM UserRoleAssignment a WHERE a.role.id IN :ids AND a.active = true GROUP BY a.role.id")
    List<Object[]> countActiveByRoleIds(@Param("ids") java.util.Collection<UUID> ids);

    /** Accounts of the given types holding at least one active assignment. */
    @Query("SELECT COUNT(DISTINCT a.userId) FROM UserRoleAssignment a, com.vidya.security.entity.PlatformUser u "
            + "WHERE u.id = a.userId AND a.active = true AND u.platformRole IN :types")
    long countUsersWithAssignments(@Param("types") java.util.Collection<com.vidya.security.entity.PlatformRole> types);
}
