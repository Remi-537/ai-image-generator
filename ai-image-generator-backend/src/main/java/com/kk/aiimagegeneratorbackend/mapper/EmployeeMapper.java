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

    @Select("SELECT " + FIELDS + " FROM employees WHERE username = #{username}")
    Employee byUsername(String username);

    @Select("SELECT " + FIELDS + " FROM employees WHERE id = #{id}")
    Employee byId(String id);

    @Select("SELECT " + FIELDS + " FROM employees WHERE username = #{username} FOR UPDATE")
    Employee lockUsername(String username);

    @Select("SELECT " + FIELDS + " FROM employees WHERE id = #{id} FOR UPDATE")
    Employee lockId(String id);

    @Select("SELECT " + FIELDS + " FROM employees ORDER BY admin DESC, username")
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
            """)
    Employee bySession(String tokenHash, long now);

    @Insert("""
            INSERT INTO employee_sessions (token_hash, employee_id, expires_at)
            VALUES (#{tokenHash}, #{employeeId}, #{expiresAt})
            """)
    void session(String tokenHash, String employeeId, long expiresAt);

    @Delete("DELETE FROM employee_sessions WHERE expires_at <= #{now}")
    void deleteExpired(long now);

    @Delete("DELETE FROM employee_sessions WHERE token_hash = #{tokenHash}")
    void logout(String tokenHash);

    @Delete("DELETE FROM employee_sessions WHERE employee_id = #{id}")
    void revokeSessions(String id);

    @Update("UPDATE employees SET password_hash = #{hash} WHERE id = #{id}")
    void password(String id, String hash);

    @Update("UPDATE employees SET active = #{active} WHERE id = #{id} AND admin = FALSE")
    void active(String id, boolean active);
}
