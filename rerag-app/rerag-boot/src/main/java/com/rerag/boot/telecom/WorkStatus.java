package com.rerag.boot.telecom;

import com.rerag.boot.iam.TenantDirectory.Session;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import static com.rerag.boot.telecom.OperatorIndex.Scene;
import static com.rerag.boot.telecom.CaseBook.Ticket;
import static com.rerag.boot.telecom.DispatchClient.Snapshot;

/** Reconcile handbook scope, SQL ownership/lifecycle and a short-lived dispatch observation. */
@Service
@Profile("lab")
@ConditionalOnProperty(name="rerag.telecom.dispatch")
final class WorkStatus {
    record Result(String outcome, String message, Long sqlRevision, Long dispatchRevision, Long observedAt) {}

    private static final Map<Scene,Map<String,String>> LABELS = Map.of(
            Scene.SHOP, Map.of("RENEWED","营业厅续约已生效。"),
            Scene.FIELD, Map.of("BOOKED","已预约。具体到场时间请以派单通知为准。",
                    "WAITING","正在排队，暂未安排上门。"),
            Scene.NETWORK, Map.of("CHECKING","正在观察链路，尚未确认恢复。","RESOLVED","已完成复核并销障。"));
    private final CaseBook cases;
    private final DispatchClient dispatch;

    WorkStatus(CaseBook cases, DispatchClient dispatch) {
        this.cases = cases;
        this.dispatch = dispatch;
    }

    List<CaseBook.Count> stats(Session user) { return cases.stats(user); }

    static Result manual() {
        return new Result("MANUAL","未取得可信的当前状态，请人工核对，勿按手册推断进度。",null,null,null);
    }

    private static Result hidden() {
        return new Result("NOT_AVAILABLE","无法核对该单，请检查账号、单号、场景和适用对象。",null,null,null);
    }

    private static Result cancelled(Ticket ticket) {
        return new Result("CANCELLED","业务库已撤单，原安排无效。",ticket.version(),null,null);
    }

    // Bind free text only to an owned SQL row. Bare status requests must contain no other subject.
    Result lookup(Session user, Scene scene, String number, String question) {
        try {
            Ticket owned = cases.find(user,scene,number);
            if (owned == null) return hidden();
            String compact = question.replaceAll("\\s+","");
            String subject = owned.subject().replace(" ","");
            String other = compact.toUpperCase(Locale.ROOT).replace(number,"")
                    .replaceAll("工单|订单|单号|查询|请|查一下|派单|当前|的|进度|状态|如何|怎样|[？?。，：:]","");
            if (!other.isEmpty() && !compact.contains(subject)) return hidden();
            return resolve(user,scene,number,owned.subject());
        } catch (DataAccessException unavailable) {
            return manual();
        }
    }

    Result resolve(Session user, Scene scene, String number, String subject) {
        if (subject.isBlank()) return hidden();
        try {
            Ticket before = cases.find(user,scene,number);
            if (before == null || !subject.equals(before.subject())) return hidden();
            if ("CANCELLED".equals(before.lifecycle())) return cancelled(before);
            if (!"OPEN".equals(before.lifecycle())) return manual();

            // Do not hold a SQL connection while waiting for the second system.
            Snapshot current = dispatch.lookup(scene,before.reference());
            Ticket after = cases.find(user,scene,number);
            if (after == null || !subject.equals(after.subject())) return hidden();
            if ("CANCELLED".equals(after.lifecycle())) return cancelled(after);
            if (!before.equals(after)) return manual();
            return reconcile(scene,after,current,Instant.now().getEpochSecond());
        } catch (DataAccessException unavailable) {
            return manual();
        }
    }

    static Result reconcile(Scene scene, Ticket ticket, Snapshot value, long now) {
        if (value == null || !Boolean.TRUE.equals(value.available()) || value.scene()!=scene
                || !ticket.reference().equals(value.reference()) || value.state()==null
                || value.revision()==null || value.revision()<1 || value.observedAt()==null
                || value.observedAt()<now-30 || value.observedAt()>now+5) return manual();
        var label = "CANCELLED".equals(value.state()) ? "调度已撤单，请核对业务库后再办理。"
                : LABELS.get(scene).get(value.state());
        if (label == null) return manual();
        return new Result(value.state(),label,ticket.version(),value.revision(),value.observedAt());
    }
}
