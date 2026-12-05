package com.vidya.master.school.repository;

import com.vidya.master.school.entity.SchoolBranch;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.Collection;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA Repository for {@link SchoolBranch} entity.
 */
@Repository
public interface SchoolBranchRepository extends JpaRepository<SchoolBranch, UUID> {

    Optional<SchoolBranch> findByBranchCode(String branchCode);

    List<SchoolBranch> findBySchoolId(UUID schoolId);

    Page<SchoolBranch> findBySchoolId(UUID schoolId, Pageable pageable);

    Optional<SchoolBranch> findBySchoolIdAndMainBranchTrue(UUID schoolId);

    long countBySchoolId(UUID schoolId);

    /** Branch count per school for the given schools, in one query: rows of {@code [schoolId, count]}. */
    @Query("SELECT b.school.id, COUNT(b) FROM SchoolBranch b WHERE b.school.id IN :schoolIds GROUP BY b.school.id")
    List<Object[]> countBySchoolIds(@Param("schoolIds") Collection<UUID> schoolIds);

    /** The main branch of each of the given schools, in one query. */
    @Query("SELECT b FROM SchoolBranch b WHERE b.school.id IN :schoolIds AND b.mainBranch = true")
    List<SchoolBranch> findMainBranchesBySchoolIds(@Param("schoolIds") Collection<UUID> schoolIds);

    /** A branch only if it belongs to the given school. */
    Optional<SchoolBranch> findByIdAndSchoolId(UUID id, UUID schoolId);

    /**
     * The given school's branch with this code (uses the unique index on {@code branch_code}); a branch
     * of another school is never returned.
     */
    Optional<SchoolBranch> findBySchoolIdAndBranchCode(UUID schoolId, String branchCode);
}
