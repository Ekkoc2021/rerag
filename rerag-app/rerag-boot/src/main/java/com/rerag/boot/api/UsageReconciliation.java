package com.rerag.boot.api;

import com.rerag.boot.iam.TenantDirectory;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Billing is evidence from a different source. Never update the measured usage to force a match. */
@RestController
@Profile("lab")
@ConditionalOnProperty(name="rerag.live.enabled", havingValue="true")
@RequestMapping("/api/v1/answers/reconciliation")
public final class UsageReconciliation {
    private final JdbcTemplate db;
    private final TenantDirectory directory;
    private final TransactionTemplate tx;

    public record Line(String id, String model, Integer input, Integer output, Integer reasoning,
                       BigDecimal amount, String currency) {}
    public record Statement(String reference, List<Line> lines) {}
    public record Imported(int added, int duplicates) {}
    public record Report(Map<String,Object> internal, List<Map<String,Object>> checks,
                         List<Map<String,Object>> totals, List<Map<String,Object>> exceptions) {}

    public UsageReconciliation(JdbcTemplate db, TenantDirectory directory, PlatformTransactionManager manager) {
        this.db = db;
        this.directory = directory;
        this.tx = new TransactionTemplate(manager);
        db.execute("""
                create table if not exists live_bill(
                  tenant text not null, provider_id text not null, model text not null,
                  input integer not null, output integer not null, reasoning integer,
                  amount numeric(22,10), currency text, reference text not null,
                  actor text not null, created timestamptz not null default now(),
                  primary key(tenant,provider_id))
                """);
    }

    private static void require(boolean condition) {
        if (!condition) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid provider statement");
    }

    static List<Line> validate(Statement statement) {
        require(statement != null && LiveReceipts.validId(statement.reference));
        require(statement.lines != null && !statement.lines.isEmpty() && statement.lines.size() <= 200);
        Set<String> seen = new HashSet<>();
        for (var l : statement.lines) {
            require(l != null && LiveReceipts.validId(l.id) && LiveReceipts.validId(l.model) && seen.add(l.id));
            require(l.input != null && l.input >= 0 && l.output != null && l.output >= 0);
            require(l.reasoning == null || (l.reasoning >= 0 && l.reasoning <= l.output));
            require((l.amount == null && l.currency == null) || (l.amount != null && l.currency != null
                    && l.currency.matches("[A-Z]{3}") && l.amount.signum() >= 0
                    && l.amount.scale() <= 10 && l.amount.scale() >= -11 && l.amount.precision()-l.amount.scale() <= 12));
        }
        // Concurrent imports lock overlapping provider ids in the same order.
        return statement.lines.stream().sorted(Comparator.comparing(Line::id)).toList();
    }

    @PostMapping
    public Imported upload(@RequestHeader("X-User-Id") String actor, @RequestBody Statement statement) {
        var tenant = directory.current(actor).tenant();
        var lines = validate(statement);
        return tx.execute(status -> {
            int added = 0;
            for (Line l : lines) {
                int count = db.update("""
                        insert into live_bill(tenant,provider_id,model,input,output,reasoning,amount,currency,reference,actor)
                        values (?,?,?,?,?,?,?,?,?,?) on conflict do nothing
                        """,tenant,l.id,l.model,l.input,l.output,l.reasoning,l.amount,l.currency,statement.reference,actor);
                if (count == 0 && !Boolean.TRUE.equals(db.queryForObject("""
                        select model=? and input=? and output=? and reasoning is not distinct from ?::integer
                          and amount is not distinct from ?::numeric and currency is not distinct from ?::text
                        from live_bill where tenant=? and provider_id=?
                        """,Boolean.class,l.model,l.input,l.output,l.reasoning,l.amount,l.currency,tenant,l.id))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"Conflicting statement, batch rolled back");
                }
                added += count;
            }
            return new Imported(added, lines.size()-added);
        });
    }

    // Only runs written by v40 have an end-to-end key. Count missing close events separately.
    private static final String INTERNAL = """
            with calls as (
              select turn_id, sum(input) as tokens_in, sum(output) as tokens_out,
                     bool_and(complete) as complete, max(created) as latest
              from live_generation where tenant=? and tracked group by turn_id
            ), turns as (
              select * from live_turn_usage where tenant=? and turn_id is not null
            )
            select count(*) as turns,
              count(*) filter(where t.turn_id is null and latest >= now()-interval '1 minute') as pending,
              count(*) filter(where t.turn_id is null and latest < now()-interval '1 minute') as unclosed,
              count(*) filter(where t.turn_id is not null and (t.missing_receipt or not coalesce(c.complete,true))) as incomplete,
              count(*) filter(where t.turn_id is not null and not t.missing_receipt and coalesce(c.complete,true)
                and (t.input<>coalesce(tokens_in,0) or t.output<>coalesce(tokens_out,0))) as mismatched,
              count(*) filter(where t.turn_id is not null and not t.missing_receipt and coalesce(c.complete,true)
                and t.input=coalesce(tokens_in,0) and t.output=coalesce(tokens_out,0)) as balanced
            from calls c full join turns t using(turn_id)
            """;

    private static final String CHECKS = """
            with calls as (
              select *, count(*) over(partition by response_id) as copies
              from live_generation where tenant=? and tracked
            ), bills as (
              select * from live_bill where tenant=?
            ), checks as (
              select coalesce(c.created,b.created) as created, c.node, c.route, b.reference,
                right(coalesce(response_id,provider_id,c.id::text),8) as suffix,
                c.input as observed_in, c.output as observed_out, b.input as billed_in,b.output as billed_out,
                case when c.id is null then 'BILL_ONLY'
                  when c.result='PENDING' and c.created>=now()-interval '1 minute' then 'PENDING'
                  when c.response_id is null then 'NO_ID'
                  when copies>1 then 'AMBIGUOUS'
                  when b.provider_id is null and not c.complete then 'INCOMPLETE'
                  when b.provider_id is null then 'AWAITING'
                  when c.model<>b.model or c.input<>b.input or c.output<>b.output
                    or c.reasoning<>b.reasoning then 'DIFFERENCE'
                  when not c.complete or (b.reasoning is not null and c.reasoning is null) then 'SUPPLEMENT'
                  else 'MATCH' end as state
              from calls c full join bills b on c.response_id=b.provider_id
            )
            """;

    @GetMapping
    public Report report(@RequestHeader("X-User-Id") String actor) {
        String tenant = directory.current(actor).tenant();
        return tx.execute(status -> {
            db.execute("set transaction isolation level repeatable read, read only");
            return new Report(db.queryForMap(INTERNAL, tenant, tenant),
                    db.queryForList(CHECKS+"select state,count(*) as n from checks group by state order by state",tenant,tenant),
                    db.queryForList("""
                        select currency, count(*) as lines, sum(amount)::text as amount,
                          sum(input) as tokens_in,sum(output) as tokens_out
                        from live_bill where tenant=? group by currency order by currency
                        """,tenant),
                    db.queryForList(CHECKS+"""
                        select * from checks where state not in ('MATCH','AWAITING','PENDING')
                        order by created desc limit 20
                        """,tenant,tenant));
        });
    }
}
