package com.interndrops.backend.user;

public record User(String email, boolean paused, boolean instantAlerts, Preferences preferences) {
}
