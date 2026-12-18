package dev.nightjar.monitor;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

/**
 * Lookups for requests are scoped to the owner, so other users' monitors look
 * non-existent.
 */
interface MonitorRepository extends JpaRepository<Monitor, Long> {

	Page<Monitor> findByUserId(long userId, Pageable pageable);

	List<Monitor> findByUserId(long userId);

	List<Monitor> findByUserIdAndIdIn(long userId, Collection<Long> ids);

	Optional<Monitor> findByIdAndUserId(long id, long userId);

	boolean existsByIdAndUserId(long id, long userId);

	long countByUserId(long userId);

	/**
	 * Locks the owner's row, so that concurrent creations by one user run one after
	 * another. NO KEY: inserts that reference the user are not blocked.
	 */
	@Query(value = "SELECT id FROM users WHERE id = :userId FOR NO KEY UPDATE", nativeQuery = true)
	Long lockOwner(long userId);

	/** In the order of their ids, so that two transactions doing this cannot deadlock. */
	@Query(value = "SELECT id FROM monitors WHERE user_id = :userId ORDER BY id FOR UPDATE", nativeQuery = true)
	List<Long> lockOwned(long userId);

	/** Locks the row: the scheduler updates the same one concurrently. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select m from Monitor m where m.id = :id and m.userId = :userId")
	Optional<Monitor> findForUpdate(long id, long userId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select m from Monitor m where m.id = :id")
	Optional<Monitor> findForUpdate(long id);

}
