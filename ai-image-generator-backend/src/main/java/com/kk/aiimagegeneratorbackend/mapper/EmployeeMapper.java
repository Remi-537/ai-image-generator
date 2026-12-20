package com.kk.aiimagegeneratorbackend.mapper;

import java.util.List;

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

    @Update("UPDATE employees SET password_hash = #{hash} WHERE id = #{id}")
    void password(String id, String hash);

    @Update("UPDATE employees SET active = #{active} WHERE id = #{id} AND admin = FALSE")
    void active(String id, boolean active);

    @Update("UPDATE employees SET username = #{username}, display_name = #{displayName} WHERE id = #{id} AND admin = FALSE")
    void updateProfile(String id, String username, String displayName);

    @Insert("INSERT INTO employee_deletions (employee_id, deleted_at) VALUES (#{id}, #{deletedAt})")
    void markDeleted(String id, long deletedAt);
}
