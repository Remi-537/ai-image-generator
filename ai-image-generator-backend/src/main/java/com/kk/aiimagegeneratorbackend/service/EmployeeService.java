package com.kk.aiimagegeneratorbackend.service;

import java.util.List;

import com.kk.aiimagegeneratorbackend.model.Employee.Profile;

public interface EmployeeService {

    record Login(Profile employee) {
    }

    void initializeAdministrator(String username, char[] password);

    Login login(String username, String password);

    Profile authenticate();

    Runnable sessionCheck();

    void logout();

    void changePassword(Profile employee, String current, String password);

    List<Profile> list(Profile admin);

    Profile detail(Profile admin, String id);

    Profile create(Profile admin, String username, String displayName, String password);

    Profile update(Profile admin, String id, String username, String displayName);

    void delete(Profile admin, String id);

    void kickout(Profile admin, String id);

    void active(Profile admin, String id, boolean active);

    void resetPassword(Profile admin, String id, String password);
}
