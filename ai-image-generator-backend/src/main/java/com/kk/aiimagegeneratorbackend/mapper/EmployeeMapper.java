package com.kk.aiimagegeneratorbackend.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.kk.aiimagegeneratorbackend.model.Employee;

@Mapper
public interface EmployeeMapper {

    String FIELDS = "id, username, display_name AS displayName, password_hash AS passwordHash, admin, active";
    String VISIBLE = "NOT EXISTS (SELECT 1 FROM employee_deletions d WHERE d.employee_id = employees.id)";

    @Select("SELECT COUNT(*) FROM employees WHERE admin = TRUE")
    int administrators();

    @Select("SELECT " + FIELDS + " FROM employees WHERE username = #{username} AND " + VISIBLE + " FOR UPDATE")
    Employee lockUsername(String username);

    @Select("SELECT " + FIELDS + " FROM employees WHERE id = #{id} AND " + VISIBLE + " FOR UPDATE")
    Employee lockId(String id);

    @Select("SELECT " + FIELDS + " FROM employees WHERE id = #{id} AND " + VISIBLE)
    Employee find(String id);

    @Select("SELECT " + FIELDS + " FROM employees WHERE " + VISIBLE + " ORDER BY admin DESC, username")
    List<Employee> list();

    @Insert("""
            INSERT INTO employees (id, username, display_name, password_hash, admin, active)
            VALUES (#{id}, #{username}, #{displayName}, #{passwordHash}, #{admin}, #{active})
            """)
    void insert(Employee employee);

    @Select("""
            SELECT e.id, e.username, e.display_name AS displayName, e.password_hash AS passwordHash, e.admin, e.active
            FROM employee_sessions s JOIN employees e ON s.employee_id = e.id
            WHERE s.token_hash = #{tokenHash} AND s.expires_at > #{now} AND e.active = TRUE
            AND NOT EXISTS (SELECT 1 FROM employee_deletions d WHERE d.employee_id = e.id)
            """)
    Employee bySession(String tokenHash, long now);

    @Insert("""
            INSERT INTO employee_sessions (token_hash, employee_id, expires_at)
            VALUES (#{tokenHash}, #{employeeId}, #{expiresAt})
            """)
    void session(String tokenHash, String employeeId, long expiresAt);

    @Delete("DELETE FROM employee_sessions WHERE token_hash = #{tokenHash}")
    void logout(String tokenHash);

    @Delete("DELETE FROM employee_sessions WHERE employee_id = #{id}")
    void revokeSessions(String id);

    @Update("UPDATE employees SET password_hash = #{hash} WHERE id = #{id}")
    void password(String id, String hash);

    @Update("UPDATE employees SET active = #{active} WHERE id = #{id} AND admin = FALSE")
    void active(String id, boolean active);

    @Update("UPDATE employees SET username = #{username}, display_name = #{displayName} WHERE id = #{id} AND admin = FALSE")
    void updateProfile(String id, String username, String displayName);

    @Insert("INSERT INTO employee_deletions (employee_id, deleted_at) VALUES (#{id}, #{deletedAt})")
    void markDeleted(String id, long deletedAt);
}
