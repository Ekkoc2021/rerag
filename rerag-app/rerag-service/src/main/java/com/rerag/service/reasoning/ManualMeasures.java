package com.rerag.service.reasoning;

/** A single capture group, longest forms first. Used for both questions and cited amounts. */
public final class ManualMeasures {
    private ManualMeasures() {}

    public static final String UNIT = "(个?(?:自然日|工作日|自然月|小时)|人民币|日元|美元|欧元|英镑|分钟|个月|公里|厘米|千米|毫秒|"
            + "MBPS|KBPS|GB|MB|KB|TB|元|天|日|月|年|周|次|笔|通|个|条|份|秒|人|台|张|单|件|米|对)";

    public static String normalize(String unit) {
        return unit.startsWith("个") && unit.length()>1 && !unit.equals("个月") ? unit.substring(1) : unit;
    }
}
