package com.rerag.boot.telecom;

import java.util.List;
import java.util.regex.Pattern;

/** Reject a proposed entailment when it answers the wrong relation. Never adds a fact. */
final class RequestedRelation {
    private RequestedRelation() {}

    private static final Pattern PROCEDURE = Pattern.compile(
            "(?:如何|怎么|怎样|去哪|在哪|从哪).{0,10}(?:申请|取得|获取|获得|开通|办理|领取).{0,12}(?:权|资格|许可)"
            + "|(?:权[限利]?|资格|许可).{0,10}(?:如何|怎么|怎样|去哪|在哪|从哪).{0,8}(?:申请|取得|获取|获得|开通|办理|领取)"
            + "|(?:申请|办理|获取|开通).{0,8}(?:步骤|流程|手续)|(?:什么|哪些|何种|啥).{0,4}手续");
    private static final Pattern PROCESS_EVIDENCE = Pattern.compile(
            "流程|步骤|手续|渠道|路径|入口|申请方式|办理方式|前往|登录|填写|上传|递交|向.{1,10}(?:申请|提交)|先.{1,16}再");
    private static final Pattern APPROVAL = Pattern.compile(
            "(?:能|会|能否|是否|一定|保证|必然|条件|要求|怎样|如何|怎么).{0,12}(?:通过(?=审核|审批|[吗呢么]|$)|批准|获批)"
            + "|(?:审核|审批|批准|通过).{0,6}(?:条件|标准|要求|判据)");
    private static final Pattern DECISION_EVIDENCE = Pattern.compile(
            "审核条件|审批条件|通过标准|审核标准|通过条件|不保证|不一定|不承诺|(?:即|可|将|方可|不予|才|才能|自动)(?:审核)?(?:通过(?=审核|审批|[吗呢么]|$)|批准|获批)");
    private static final Pattern QUESTION = Pattern.compile(
            "什么|哪[里些个儿]|如何|怎么|怎样|几[个次笔天日张]|多少|能否|是否|谁|[吗么]$");

    static boolean isQuestion(String fragment) {
        return QUESTION.matcher(fragment).find() || PROCEDURE.matcher(fragment).find();
    }

    static boolean unsupported(String fragment, List<String> evidence) {
        if (PROCEDURE.matcher(fragment).find() && evidence.stream().noneMatch(PROCESS_EVIDENCE.asPredicate()))
            return true;
        return APPROVAL.matcher(fragment).find() && evidence.stream().noneMatch(DECISION_EVIDENCE.asPredicate());
    }
}
