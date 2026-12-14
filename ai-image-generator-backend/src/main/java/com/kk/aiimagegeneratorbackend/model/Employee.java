package com.kk.aiimagegeneratorbackend.model;

public record Employee(String id, String username, String displayName, String passwordHash,
                       boolean admin, boolean active) {

    public Profile profile() {
        return new Profile(id, username, displayName, admin, active);
    }

    public record Profile(String id, String username, String displayName, boolean admin, boolean active) {
    }
}
