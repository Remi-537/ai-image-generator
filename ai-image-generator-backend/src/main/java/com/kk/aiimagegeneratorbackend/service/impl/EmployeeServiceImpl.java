package com.kk.aiimagegeneratorbackend.service.impl;

import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.kk.aiimagegeneratorbackend.mapper.EmployeeMapper;
import com.kk.aiimagegeneratorbackend.model.Employee;
import com.kk.aiimagegeneratorbackend.model.Employee.Profile;
import com.kk.aiimagegeneratorbackend.service.EmployeeService;

@Service
public class EmployeeServiceImpl implements EmployeeService {

    private final EmployeeMapper mapper;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    public EmployeeServiceImpl(EmployeeMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void initializeAdministrator(String username, char[] password) {
        if (mapper.administrators() != 0) {
            throw new IllegalStateException("数据库已存在管理员");
        }
        insert(username(username), "管理员", CharBuffer.wrap(password), true);
    }

    @Override
    @Transactional
    public Login login(String username, String password) {
        if (username == null || password == null || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw unauthorized("账号或密码不正确");
        }
        Employee employee = mapper.lockUsername(username.strip().toLowerCase(Locale.ROOT));
        if (employee == null || !employee.active() || !encoder.matches(password, employee.passwordHash())) {
            throw unauthorized("账号或密码不正确，或账号已停用");
        }
        long now = System.currentTimeMillis();
        String token = UUID.randomUUID() + "." + UUID.randomUUID();
        mapper.session(hash(token), employee.id(), now + Duration.ofDays(30).toMillis());
        return new Login(token, employee.profile());
    }

    @Override
    public Profile authenticate(String authorization) {
        Employee employee = mapper.bySession(tokenHash(authorization), System.currentTimeMillis());
        if (employee == null) {
            throw unauthorized("请重新登录");
        }
        return employee.profile();
    }

    @Override
    public void logout(String authorization) {
        mapper.logout(tokenHash(authorization));
    }

    @Override
    @Transactional
    public void changePassword(Profile employee, String current, String password) {
        Employee account = mapper.lockId(employee.id());
        if (account == null || current == null || current.getBytes(StandardCharsets.UTF_8).length > 72
                || !account.active() || !encoder.matches(current, account.passwordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "当前密码不正确");
        }
        updatePassword(account.id(), password);
    }

    @Override
    public List<Profile> list(Profile admin) {
        requireAdmin(admin);
        return mapper.list().stream().map(Employee::profile).toList();
    }

    @Override
    public Profile detail(Profile admin, String id) {
        requireAdmin(admin);
        Employee employee = mapper.find(id);
        if (employee == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到员工");
        return employee.profile();
    }

    @Override
    public Profile create(Profile admin, String username, String displayName, String password) {
        requireAdmin(admin);
        return insert(username(username), displayName(displayName), password, false).profile();
    }

    @Override
    @Transactional
    public Profile update(Profile admin, String id, String username, String displayName) {
        requireAdmin(admin);
        Employee employee = managedEmployee(id);
        String account = username(username);
        String name = displayName(displayName);
        try {
            mapper.updateProfile(employee.id(), account, name);
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该员工账号已存在");
        }
        return new Profile(employee.id(), account, name, false, employee.active());
    }

    @Override
    @Transactional
    public void delete(Profile admin, String id) {
        requireAdmin(admin);
        Employee employee = managedEmployee(id);
        mapper.active(employee.id(), false);
        mapper.markDeleted(employee.id(), System.currentTimeMillis());
        mapper.revokeSessions(employee.id());
    }

    @Override
    @Transactional
    public void active(Profile admin, String id, boolean active) {
        requireAdmin(admin);
        Employee employee = managedEmployee(id);
        mapper.active(employee.id(), active);
        if (!active) {
            mapper.revokeSessions(employee.id());
        }
    }

    @Override
    @Transactional
    public void resetPassword(Profile admin, String id, String password) {
        requireAdmin(admin);
        updatePassword(managedEmployee(id).id(), password);
    }

    private Employee insert(String username, String name, CharSequence password, boolean admin) {
        Employee employee = new Employee(UUID.randomUUID().toString(), username, name, encode(password), admin, true);
        try {
            mapper.insert(employee);
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该员工账号已存在");
        }
        return employee;
    }

    private Employee managedEmployee(String id) {
        Employee employee = mapper.lockId(id);
        if (employee == null || employee.admin()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到可管理的员工");
        }
        return employee;
    }

    private void updatePassword(String id, String password) {
        mapper.password(id, encode(password));
        mapper.revokeSessions(id);
    }

    private String encode(CharSequence password) {
        if (password == null || password.length() < 8 || StandardCharsets.UTF_8.encode(CharBuffer.wrap(password)).remaining() > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码至少 8 个字符，且不能超过 72 字节");
        }
        return encoder.encode(password);
    }

    private String username(String username) {
        String normalized = username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9._-]{3,40}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "账号需为 3 至 40 位字母、数字、点或下划线、短横线");
        }
        return normalized;
    }

    private String displayName(String displayName) {
        String name = displayName == null ? "" : displayName.strip();
        if (name.isEmpty() || name.length() > 60) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1 至 60 个字符的员工姓名");
        }
        return name;
    }

    private void requireAdmin(Profile employee) {
        if (!employee.admin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅管理员可以管理员工账号");
        }
    }

    private String tokenHash(String authorization) {
        if (authorization == null || !authorization.matches("Bearer [0-9a-f-]{36}\\.[0-9a-f-]{36}")) {
            throw unauthorized("请先登录");
        }
        return hash(authorization.substring(7));
    }

    private String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算会话摘要", exception);
        }
    }

    private ResponseStatusException unauthorized(String message) {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, message);
    }
}
