package com.rerag.boot.telecom;

import com.rerag.boot.api.AnswerResponse;
import com.rerag.boot.iam.TenantDirectory;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import static com.rerag.boot.telecom.OperatorIndex.Scene;

/** One read-only tool. Live observations are delivered after the durable policy turn.
 * They never become cached policy evidence, chat history or feedback training material. */
@Service
@Profile("lab")
@ConditionalOnProperty(name="rerag.telecom.dispatch")
public final class TicketTool {
    private static final Pattern INTENT = Pattern.compile("工单|订单|派单|单号|调度进度");
    private static final Pattern REF = Pattern.compile("(?i)(?<![A-Z0-9])[SFN]\\d{3}(?![A-Z0-9])");
    private final WorkStatus status;
    private final TenantDirectory directory;
    public record Delivery(AnswerResponse answer, String route) {}

    public TicketTool(WorkStatus status, TenantDirectory directory) {
        this.status=status;
        this.directory=directory;
    }

    public static boolean requested(String question) {
        return question!=null && INTENT.matcher(question).find()
                && (REF.matcher(question).find() || FactBook.requestsStatus(question) &&
                    question.matches("(?s).*(当前|进度|状态|查询|查一下).*"));
    }

    public static String withoutReference(String question) {
        return requested(question) ? REF.matcher(question).replaceAll("（编号已省略）") : question;
    }

    static String reference(String question) {
        var match=REF.matcher(question);
        if (!match.find()) return "";
        String ref=match.group().toUpperCase(Locale.ROOT);
        return match.find() ? "" : ref;
    }

    public Delivery deliver(String actor, String question, AnswerResponse policy) {
        String ref=reference(question);
        if (ref.isEmpty()) return new Delivery(policy,"MISSING_OR_MULTIPLE");
        var session=directory.current(actor);
        if (!session.access().spaces().contains("course")) return new Delivery(policy,"NOT_AVAILABLE");
        var scene=switch (ref.charAt(0)) {
            case 'S' -> Scene.SHOP;
            case 'F' -> Scene.FIELD;
            default -> Scene.NETWORK;
        };
        var progress=status.lookup(session,scene,ref,question);
        String state=progress.outcome();
        boolean supported=progress.sqlRevision()!=null;
        var citations=new ArrayList<>(policy.citations());
        String message=progress.message();
        if (supported) {
            String origin="业务库 v"+progress.sqlRevision();
            if (progress.observedAt()!=null)
                origin+=" · 调度 v"+progress.dispatchRevision()+" · "+java.time.Instant.ofEpochSecond(progress.observedAt());
            long revision=progress.dispatchRevision()==null ? progress.sqlRevision() : progress.dispatchRevision();
            citations.add(new AnswerResponse.Citation("observation:"+scene.name(),revision,origin,message));
            message+=" ["+citations.size()+"]";
        }
        if (citations.isEmpty()) return new Delivery(policy,state);
        String text=policy.answer()==null ? "" : policy.answer()+"\n";
        text+="当前进度 · "+message;
        var combined=new AnswerResponse("ANSWER_READY",text,citations,null,null,!supported,
                supported ? null : "status_unavailable",policy.rounds(),false,policy.traceId(),
                policy.originalAnswer(),null,policy.conversationId(),policy.messageId(),policy.rewrittenQuestion());
        return new Delivery(combined,state);
    }
}
