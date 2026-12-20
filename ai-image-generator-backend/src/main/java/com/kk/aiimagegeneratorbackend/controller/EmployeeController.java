package com.kk.aiimagegeneratorbackend.controller;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
    public ResponseEntity<Login> login(@RequestBody Credentials request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(employees.login(request.username(), request.password()));
    }

    @GetMapping("/session")
    public ResponseEntity<Profile> session() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(employees.authenticate());
    }

    @PostMapping("/session/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout() {
        employees.logout();
    }

    @PostMapping("/session/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void password(@RequestBody Password request) {
        employees.changePassword(employees.authenticate(), request.current(), request.password());
    }

    @GetMapping("/employees")
    public List<Profile> list() {
        return employees.list(employees.authenticate());
    }

    @GetMapping("/employees/{id}")
    public Profile detail(@PathVariable String id) {
        return employees.detail(employees.authenticate(), id);
    }

    @PostMapping("/employees")
    @ResponseStatus(HttpStatus.CREATED)
    public Profile create(@RequestBody Credentials request) {
        return employees.create(employees.authenticate(), request.username(), request.displayName(), request.password());
    }

    @PatchMapping("/employees/{id}")
    public Profile update(@PathVariable String id, @RequestBody ProfileUpdate request) {
        return employees.update(employees.authenticate(), id, request.username(), request.displayName());
    }

    @DeleteMapping("/employees/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        employees.delete(employees.authenticate(), id);
    }

    @PostMapping("/employees/{id}/kickout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void kickout(@PathVariable String id) {
        employees.kickout(employees.authenticate(), id);
    }

    @PostMapping("/employees/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void active(@PathVariable String id, @RequestBody Status request) {
        employees.active(employees.authenticate(), id, request.active());
    }

    @PostMapping("/employees/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@PathVariable String id, @RequestBody Password request) {
        employees.resetPassword(employees.authenticate(), id, request.password());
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
