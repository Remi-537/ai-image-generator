package com.kk.aiimagegeneratorbackend.controller;

import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.kk.aiimagegeneratorbackend.model.Employee.Profile;
import com.kk.aiimagegeneratorbackend.service.EmployeeService;
import com.kk.aiimagegeneratorbackend.service.EmployeeService.Login;

@RestController
@RequestMapping("/api")
public class EmployeeController {

    private final EmployeeService employees;

    public EmployeeController(EmployeeService employees) {
        this.employees = employees;
    }

    @PostMapping("/session")
    public Login login(@RequestBody Credentials request) {
        return employees.login(request.username(), request.password());
    }

    @PostMapping("/session/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token) {
        employees.logout(token);
    }

    @PostMapping("/session/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void password(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                         @RequestBody Password request) {
        employees.changePassword(employees.authenticate(token), request.current(), request.password());
    }

    @GetMapping("/employees")
    public List<Profile> list(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token) {
        return employees.list(employees.authenticate(token));
    }

    @GetMapping("/employees/{id}")
    public Profile detail(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                          @PathVariable String id) {
        return employees.detail(employees.authenticate(token), id);
    }

    @PostMapping("/employees")
    @ResponseStatus(HttpStatus.CREATED)
    public Profile create(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                          @RequestBody Credentials request) {
        return employees.create(employees.authenticate(token), request.username(), request.displayName(), request.password());
    }

    @PatchMapping("/employees/{id}")
    public Profile update(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                          @PathVariable String id, @RequestBody ProfileUpdate request) {
        return employees.update(employees.authenticate(token), id, request.username(), request.displayName());
    }

    @DeleteMapping("/employees/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                       @PathVariable String id) {
        employees.delete(employees.authenticate(token), id);
    }

    @PostMapping("/employees/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void active(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                       @PathVariable String id, @RequestBody Status request) {
        employees.active(employees.authenticate(token), id, request.active());
    }

    @PostMapping("/employees/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                              @PathVariable String id, @RequestBody Password request) {
        employees.resetPassword(employees.authenticate(token), id, request.password());
    }

    public record Credentials(String username, String password, String displayName) {
    }

    public record ProfileUpdate(String username, String displayName) {
    }

    public record Password(String current, String password) {
    }

    public record Status(boolean active) {
    }
}
