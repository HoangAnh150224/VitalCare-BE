package com.vn.vitalcare.module.security.permission.repo;

import com.vn.vitalcare.domain.security.permission.Permission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

/**
 * Not row-level managed, and not by oversight — {@code permissions} is a
 * read-only catalogue written by migrations.
 */
public interface PermissionRepository
        extends JpaRepository<Permission, Long>, JpaSpecificationExecutor<Permission> {
}
