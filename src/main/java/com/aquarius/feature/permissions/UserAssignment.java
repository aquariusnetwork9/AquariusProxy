package com.aquarius.feature.permissions;

import java.util.ArrayList;
import java.util.List;

public class UserAssignment {
    public String name = "";
    public String role = "guest";
    public List<String> grants = new ArrayList<>();
    public List<String> denies = new ArrayList<>();
    public List<String> tokens = new ArrayList<>();
    public String pearlScope = "self";
    public String connectMode = "control";

    public UserAssignment() {}

    public UserAssignment(String name, String role) {
        this.name = name;
        this.role = role;
    }
}
