package com.rerag.service.context;

/** Origin of one context item. Priority order is RECENT, SUMMARY, RECALLED, EXTERNAL. */
public enum ContextSource {
    RECENT,
    SUMMARY,
    RECALLED,
    EXTERNAL
}
