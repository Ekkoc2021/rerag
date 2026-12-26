package com.rerag.service.reasoning.model;

import java.util.List;

/** Each technical claim carries its own references. Only the server renders inline markers. */
public record CourseResponse(List<Claim> claims, Boolean refused, String reason) {
    public record Claim(String text, List<String> evidenceIds) {}
}
