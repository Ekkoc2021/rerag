package com.rerag.service.reasoning;

import com.rerag.service.reasoning.prompt.PromptText;
import com.rerag.service.retrieval.EvidenceHit;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic verification of an answer draft. It never asks a model to judge another model and
 * fails closed:
 *
 * <ol>
 *   <li>the answer body must contain substantive text besides citations and at least one bracketed
 *       {@code [eN]} citation marker; an answer such as {@code [e1]。} fails;</li>
 *   <li>every marker must resolve to the eligible evidence passed to the generator;</li>
 *   <li>every citation the generator declared must be part of that eligible evidence;</li>
 *   <li>the answer is split into sentences (periods/semicolons/question and exclamation marks/
 *       newlines; a decimal point is not a boundary). A citation-only fragment is merged into the
 *       adjacent sentence. Numbered lists are not stripped: any number, including a list number,
 *       is verified as written;</li>
 *   <li>a sentence containing a number, date or time must carry its own {@code [eN]} markers.
 *       Dates and times are compared as whole tokens (YYYY-MM-DD, YYYY/MM/DD, HH:MM) so components
 *       cannot be permuted;</li>
 *   <li>a number is compared together with its sign and unit. Signs accept {@code -}, U+2212 and
 *       the Chinese "负" (spaces between sign and digits are allowed), including a sign written
 *       before a prefix unit ({@code -GEL30}). Supported units are the whitelist
 *       GEL/GB/MB/KB/TB/PB/G/Mbps/Kbps/ms/GHz/MHz, 元/天/月/年/次/小时/工作日/个/条/份/日/周/秒/分钟/人
 *       and the exact currency words 美元/欧元/人民币/日元/英镑. A bare answer number only matches
 *       a bare evidence number; a number with a unit must match value and unit. A trailing token
 *       that is a letter, Chinese character, currency symbol or other unit-like symbol but not a
 *       whitelisted unit refuses the answer. Currency symbols and {@code %} are deliberately not
 *       whitelisted. Prefix currency checks only accept the exact currency words and {@code $€£¥};
 *       other Chinese prefixes are not treated as currency. A whitelisted ASCII unit may
 *       immediately precede the number with no whitespace (for example {@code GEL30}); a
 *       non-whitelisted prefix such as {@code USD30} refuses, while whitespace-separated words such
 *       as {@code 5G 30 GEL} are not prefix units. A bare number preceded by a standalone 2-4
 *       uppercase-letter code-style token (optionally followed by a colon/whitespace, e.g. AMD 30,
 *       USD: 30) refuses instead of borrowing a bare evidence number. Currency-word suffixes are
 *       matched by longest exact word prefix (so 日元 is recognized as 日元, not 日) and bound as
 *       that exact unit, so 30 美元起 is 美元 plus trailing text;</li>
 *   <li>a contiguous ASCII letter/digit token that cannot be interpreted as a number plus a
 *       whitelisted unit, or as a whitelisted prefix unit plus a number, is treated as an
 *       identifier (for example A1, E2E, WiFi6, B2B). Its digits are not verified as numbers;
 *       instead the whole identifier must appear case-sensitively as a bounded Unicode token in
 *       the NFKC-normalized evidence cited by that sentence. Tokens longer than 64 ASCII characters
 *       refuse. A legal thousands grouping is part of the identifier token (1,200Gbps), while a
 *       grouped number with a whitelisted unit stays numeric (1,200GB). For example, A1-B2 is
 *       checked as A1 and B2 separately;</li>
 *   <li>valid grouped numbers (1-3 digits followed by comma-separated 3-digit groups, including
 *       full-width commas, or by a single space/NBSP/narrow-space + 3-digit groups) are one token
 *       normalized to the ungrouped value and bound to the unit; malformed grouping, including a
 *       comma followed by optional whitespace and a digit, is refused;</li>
 *   <li>a citation marker immediately embedded between two alphanumeric characters with no
 *       whitespace on either side (for example {@code WiFi[e1]6}, {@code 3[e1]0}) refuses instead
 *       of being concatenated or split;</li>
 *   <li>non-ASCII Unicode decimal digits always refuse. Chinese numeral sequences refuse only when
 *       immediately followed by a recognized unit (for example 三天, 三百元, 两小时); common
 *       non-quantity words such as 一次性, 一下, 两者, 十分, 万一, 一样, 一切 and 一致 pass.</li>
 * </ol>
 *
 * <p>Evidence-side borrowability is narrower than answer-side acceptance: only occurrences with a
 * recognized unit or a truly bare number (followed by sentence punctuation or the end of the
 * evidence text) enter the borrowable set. Evidence numbers with unknown units or currency symbols
 * are ignored; exact currency-word units are borrowable only by answers carrying the same unit.
 * Date/time components are verified as whole tokens rather than loose numbers.
 *
 * <p>Normalization is deliberately narrow. The answer and every evidence body go through Unicode
 * NFKC, which turns full-width digits/brackets/letters/commas into ASCII. Citation markers are
 * stripped before numeric scanning. A numeric token is a run of ASCII digits with an optional
 * fractional part and an optional sign; whitespace around units is irrelevant ({@code 100 GB} and
 * {@code 100GB} both yield 100 with unit GB). Tokens are compared by a canonical form that drops
 * grouping commas/spaces, leading zeros and trailing fractional zeros, so {@code 1,200} and
 * {@code 1 200} (including NBSP/narrow-space variants) both match {@code 1200}; {@code 06} matches
 * {@code 6} and {@code 30.0} matches {@code 30}. Date/time components are compared numerically, so
 * {@code 2026-6-1} equals {@code 2026-06-01} and {@code 9:05} equals {@code 09:05}, but
 * {@code 2026-01-06} is not {@code 2026-06-01}. Only bracketed markers are citations: bare text
 * like {@code e1} is not.
 *
 * <p>Known limits, all fail-closed: malformed grouping such as 1234,567 is not collapsed into a
 * grouped number; non-ASCII digits are refused; unit conversion across languages (days vs 天) is
 * not performed; a trailing token after a number must be a whitelisted unit, so ordinary Chinese
 * words immediately after a number also refuse; symbols such as {@code (}, {@code [}, {@code -},
 * {@code ‰}, {@code °}, {@code ′}, {@code /} immediately after a number are refused while ordinary
 * sentence punctuation is treated as a separator; a unit written before the number is recognized
 * only for supported ASCII units or exact currency/symbol checks; the sign is preserved but not
 * normalized against currency notation; a number only has to occur somewhere in the cited evidence
 * text, not in the same relation. Evidence bodies are verified against
 * {@link PromptText#evidenceText(String)}, the same truncated view the generator saw, so a number
 * that exists only in a truncated tail cannot pass. Answer drafts longer than
 * {@link AnswerGenerator#MAX_ANSWER_LENGTH} code points are rejected by the generation node before
 * verification; numeric scanning walks string indices rather than creating large per-match
 * substrings.
 */
final class AnswerVerifier {

    private static final Pattern CITATION = Pattern.compile("\\[e(\\d+)\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE_BREAK = Pattern.compile(
            "[。；;！？!?\\n\\r]+|\\.(?![0-9])");
    private static final Pattern EMBEDDED_CITATION = Pattern.compile(
            "(?<=[A-Za-z0-9])(?:\\[e\\d+\\])+(?=[A-Za-z0-9])",
            Pattern.CASE_INSENSITIVE);
    // Grouped numbers accept comma groups and single-space/NBSP/narrow-space groups.
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![0-9])(?:[+-]\\s*)?(?:"
                    + "[0-9]{1,3}(?:[,，][0-9]{3})+(?!\\d)"
                    + "|[0-9]{1,3}(?:[ \\x{00A0}\\x{202F}][0-9]{3})+(?!\\d)"
                    + "|[0-9]+)(?:\\.[0-9]+)?");
    private static final Pattern DATE_DASH = Pattern.compile(
            "(?<!\\d)(\\d{4})-(\\d{1,2})-(\\d{1,2})(?!\\d)");
    private static final Pattern DATE_SLASH = Pattern.compile(
            "(?<!\\d)(\\d{4})/(\\d{1,2})/(\\d{1,2})(?!\\d)");
    private static final Pattern TIME = Pattern.compile(
            "(?<!\\d)(\\d{1,2}):(\\d{2})(?!\\d)");
    private static final Set<String> CURRENCY_WORDS = Set.of(
            "美元", "欧元", "人民币", "日元", "英镑");
    private static final Set<String> CURRENCY_CODES = Set.of(
            "USD", "EUR", "GBP", "JPY", "CNY", "RMB");
    private static final List<String> HAN_UNITS = List.of(
            "小时", "工作日", "分钟", "元", "天", "月", "年", "次", "个", "条", "份", "日", "周",
            "秒");
    private static final List<String> COURSE_UNITS = List.of(
            "字符", "轮", "种", "道", "类", "行", "维", "段", "字节");
    // Currency words are exact-match units: 30 美元 passes only against evidence 30 美元, while a
    // bare 30 or 30 元 cannot borrow it. Currency symbols remain unsupported.
    private static final Set<String> SUPPORTED_UNITS = Set.of(
            "GEL", "GB", "MB", "KB", "TB", "PB", "G", "MBPS", "KBPS", "MS", "GHZ", "MHZ",
            "小时", "工作日", "分钟", "元", "天", "月", "年", "次", "个", "条", "份", "日", "周",
            "秒", "人", "美元", "欧元", "人民币", "日元", "英镑");
    private static final Set<String> QUANTITY_UNITS = quantityUnits();
    // An identifier token may contain a legal thousands grouping, so 1,200Gbps is one token.
    private static final Pattern IDENTIFIER_TOKEN = Pattern.compile(
            "[A-Za-z0-9]+(?:[,，][0-9]{3})*[A-Za-z0-9]*");
    private static final Pattern VALID_GROUPED_NUMBER = Pattern.compile(
            "(?<!\\d)[0-9]{1,3}(?:[,，][0-9]{3})+(?!\\d)");
    private static final Pattern NUMBER_UNIT_TOKEN = Pattern.compile(
            "(?:[0-9]{1,3}(?:[,，][0-9]{3})+|[0-9]+)([A-Za-z]+)");
    private static final Pattern UNIT_NUMBER_TOKEN = Pattern.compile(
            "([A-Za-z]+)(?:[0-9]{1,3}(?:[,，][0-9]{3})+|[0-9]+)");
    private static final int MAX_IDENTIFIER_LENGTH = 64;
    // Chinese numeral sequences only fail when immediately followed by a recognized unit. The
    // negative lookahead keeps "一次性" (one-time) from matching 一 + 次.
    private static final Pattern CHINESE_NUMERAL_QUANTITY = Pattern.compile(
            "(?!一次性)[零〇一二三四五六七八九十百千万亿两壹贰叁肆伍陆柒捌玖拾佰仟萬億廿卅]+\\s*(?:"
                    + String.join("|", QUANTITY_UNITS.stream().sorted().toList()) + ")",
            Pattern.CASE_INSENSITIVE);
    private static final String SENTENCE_PUNCTUATION = "。，、；：！？.,;:!?)]}）】》」』\"'”’…";

    // Only use on course source text. A comma and whitespace inside a Java
    // invocation separates arguments, unlike a comma inside a price.
    private static final Pattern CALL = Pattern.compile(
            "[A-Za-z_$][A-Za-z0-9_$]{0,127}\\([^()]{1,512}\\)");
    private static final Pattern ARGUMENT = Pattern.compile("(?<=\\d),\\s+(?=[+-]?\\d)");
    private static final Pattern COURSE_QUANTITY = Pattern.compile(
            "[零〇一二三四五六七八九十百千万亿两壹贰叁肆伍陆柒捌玖拾佰仟萬億廿卅]+\\s*(?:字符|轮|种|道|类|行|维|段|字节)");
    // Match whole, literal numerical examples before scanning individual numbers. Only
    // permit them when the same expression occurs in this sentence's cited source.
    private static final Pattern COURSE_LITERAL = Pattern.compile(
            "(?<![A-Za-z0-9_$])[A-Za-z_$][A-Za-z0-9_$]{0,63}\\(\\s*"
            + "[+-]?\\d+(?:\\.\\d+)?(?:,\\s+[+-]?\\d+(?:\\.\\d+)?){1,7}\\s*\\)"
            + "|(?<![.0-9a-zA-Z+-])\\d{1,6}\\s*(?:[\\p{IsHan}]{1,6}型|重叠)(?![a-zA-Z0-9\\p{IsHan}])"
            // In course material, tuple names are technical terms, not Chinese currency amounts.
            // verifySentence still requires the same complete term in this sentence's source.
            + "|(?<![0-9零〇一二三四五六七八九十百千万亿两])(?:二|三|四|五|六|七|八|九|十)元组"
            + "|第\\s*[一二三四五六七八九1-9]\\s*次"
            + "|(?<![.0-9+-])\\d{1,6}-\\d{1,6}\\s*(?:行|轮|条|字符|次)");
    private final boolean course;

    private AnswerVerifier(boolean course) {
        this.course = course;
    }

    private static Set<String> quantityUnits() {
        Set<String> units = new HashSet<>(SUPPORTED_UNITS);
        units.addAll(CURRENCY_WORDS);
        return Set.copyOf(units);
    }

    /** Verification outcome: either a violation reason or the citations the answer actually used. */
    record Verification(Optional<String> violation, List<EvidenceHit> citations) {

        Verification {
            Objects.requireNonNull(violation, "violation");
            citations = List.copyOf(Objects.requireNonNull(citations, "citations"));
            if (violation.isPresent() && !citations.isEmpty()) {
                throw new IllegalArgumentException("a failed verification must not carry citations");
            }
        }

        boolean verified() {
            return violation.isEmpty();
        }

        static Verification passed(List<EvidenceHit> citations) {
            return new Verification(Optional.empty(), citations);
        }

        static Verification failed(String reason) {
            return new Verification(Optional.of(reason), List.of());
        }
    }

    private record NumberToken(String value, String unit) {
    }

    private record NumberOccurrence(String value, String unit, String unsupported,
                                    boolean boundary) {
        static NumberOccurrence unsupported(String value, String token) {
            return new NumberOccurrence(value, "", token, false);
        }
    }

    private record UnitCandidate(String unit, String unsupported, boolean boundary) {
        static final UnitCandidate NONE = new UnitCandidate("", "", false);
        static final UnitCandidate BARE = new UnitCandidate("", "", true);

        static UnitCandidate supported(String unit) {
            return new UnitCandidate(unit, "", false);
        }

        static UnitCandidate unsupported(String token) {
            return new UnitCandidate("", token, false);
        }

        boolean isSupported() {
            return !unit.isEmpty();
        }

        boolean isUnsupported() {
            return !unsupported.isEmpty();
        }
    }

    private record SignResult(String sign, String unsupported) {
        static final SignResult NONE = new SignResult("", "");

        static SignResult of(String sign) {
            return new SignResult(sign, "");
        }

        static SignResult unsupported(String token) {
            return new SignResult("", token);
        }

        boolean isUnsupported() {
            return !unsupported.isEmpty();
        }

        boolean isNegative() {
            return "-".equals(sign);
        }
    }

    private record DateTimeToken(String key, String display) {
    }

    private record DateTimeExtraction(String masked, List<DateTimeToken> tokens) {
    }

    private record IdentifierExtraction(String masked, List<String> identifiers) {
    }

    private record ReferenceResolution(List<EvidenceHit> evidence, Optional<String> problem) {
    }

    static Verification verify(String answer, List<EvidenceHit> declaredCitations,
                               List<EvidenceHit> eligibleEvidence) {
        return verify(answer, declaredCitations, eligibleEvidence, false);
    }

    static Verification verify(String answer, List<EvidenceHit> declaredCitations,
                               List<EvidenceHit> eligibleEvidence, boolean course) {
        return new AnswerVerifier(course).check(answer, declaredCitations, eligibleEvidence);
    }

    private Verification check(String answer, List<EvidenceHit> declaredCitations,
                               List<EvidenceHit> eligibleEvidence) {
        Optional<String> answerProblem = blankAnswerProblem(answer);
        if (answerProblem.isPresent()) {
            return Verification.failed(answerProblem.get());
        }
        Optional<String> declaredProblem = declaredCitationsProblem(declaredCitations);
        if (declaredProblem.isPresent()) {
            return Verification.failed(declaredProblem.get());
        }
        List<EvidenceHit> eligible = List.copyOf(Objects.requireNonNull(
                eligibleEvidence, "eligibleEvidence"));
        Map<String, EvidenceHit> byNumber = EvidenceNumbering.number(eligible);
        Optional<String> declaredCitationProblem = verifyDeclaredCitations(
                declaredCitations, eligible);
        if (declaredCitationProblem.isPresent()) {
            return Verification.failed(declaredCitationProblem.get());
        }

        // 统一 NFKC 后再检查：全角数字/括号/字母会转成 ASCII，保证后续正则只处理一种形式。
        String normalizedAnswer = Normalizer.normalize(answer, Normalizer.Form.NFKC);
        Optional<String> contentProblem = contentProblem(normalizedAnswer);
        if (contentProblem.isPresent()) {
            return Verification.failed(contentProblem.get());
        }
        // 逐句核验：每句单独绑定引用，避免前一句的数字"借用"后一句引用的证据。
        Set<EvidenceHit> cited = new LinkedHashSet<>();
        for (String sentence : sentences(normalizedAnswer)) {
            Optional<String> problem = verifySentence(sentence, byNumber, cited);
            if (problem.isPresent()) {
                return Verification.failed(problem.get());
            }
        }
        if (cited.isEmpty()) {
            return Verification.failed("answer contains no citation");
        }
        // 返回实际被引用的证据，并保持 eligible 的原始顺序（即 e1..eN 的编号顺序）。
        List<EvidenceHit> ordered = eligible.stream()
                .distinct()
                .filter(cited::contains)
                .toList();
        return Verification.passed(ordered);
    }

    private static Optional<String> blankAnswerProblem(String answer) {
        return answer == null || answer.isBlank()
                ? Optional.of("answer is blank") : Optional.empty();
    }

    private static Optional<String> declaredCitationsProblem(List<EvidenceHit> declared) {
        return declared == null || declared.isEmpty()
                ? Optional.of("answer declared no citations") : Optional.empty();
    }

    /**
     * For the approved-excerpt path only. Compare complete quantity tokens (including the unit)
     * within one validated citation. A substring such as 二十分钟 in 一百二十分钟 is not a match.
     * Keep unmatched tokens intact so the standard checks reject them.
     */
    static String checkedRepetitions(String explanation,String literal) {
        var tokens=new HashSet<String>();
        CHINESE_NUMERAL_QUANTITY.matcher(literal).results().forEach(token->tokens.add(token.group()));
        return CHINESE_NUMERAL_QUANTITY.matcher(explanation)
                .replaceAll(token->tokens.contains(token.group()) ? "所引数量" : Matcher.quoteReplacement(token.group()));
    }

    private Optional<String> contentProblem(String normalizedAnswer) {
        if (containsNonAsciiDecimalDigit(normalizedAnswer)) {
            return Optional.of("answer contains a non-ASCII decimal digit");
        }
        String withoutCitations = CITATION.matcher(normalizedAnswer).replaceAll(" ");
        if (course) {
            // Ordinals are checked against the cited sentence below, never accepted blindly.
            withoutCitations = COURSE_LITERAL.matcher(withoutCitations).replaceAll(" ");
        }
        if (CHINESE_NUMERAL_QUANTITY.matcher(withoutCitations).find()
                || (course && COURSE_QUANTITY.matcher(withoutCitations).find())) {
            return Optional.of("answer contains a Chinese numeral quantity");
        }
        if (onlyCitations(normalizedAnswer)) {
            return Optional.of("answer contains no substantive text besides citations");
        }
        return Optional.empty();
    }

    private static boolean onlyCitations(String normalizedAnswer) {
        String remainder = CITATION.matcher(normalizedAnswer).replaceAll("");
        return remainder.codePoints().noneMatch(Character::isLetterOrDigit);
    }

    private static Optional<String> verifyDeclaredCitations(List<EvidenceHit> declared,
                                                            List<EvidenceHit> eligible) {
        for (EvidenceHit hit : declared) {
            if (!eligible.contains(hit)) {
                return Optional.of("declared citation is not eligible evidence: "
                        + EvidenceNumbering.key(hit));
            }
        }
        return Optional.empty();
    }

    private Optional<String> verifySentence(String sentence,
                                                   Map<String, EvidenceHit> byNumber,
                                                   Set<EvidenceHit> cited) {
        if (EMBEDDED_CITATION.matcher(sentence).find()) {
            return Optional.of("citation marker is embedded inside a word or number: "
                    + sentence.trim());
        }
        ReferenceResolution resolution = resolveReferences(sentence, byNumber, cited);
        if (resolution.problem().isPresent()) {
            return resolution.problem();
        }
        String withoutCitations = CITATION.matcher(sentence).replaceAll(" ");
        if (course) {
            withoutCitations = CourseQuantities.maskSupported(withoutCitations, resolution.evidence());
            Matcher literals = COURSE_LITERAL.matcher(withoutCitations);
            StringBuilder remaining = new StringBuilder(withoutCitations);
            while (literals.find()) {
                String expected = canonicalLiteral(literals.group());
                boolean found = resolution.evidence().stream()
                        .map(hit -> Normalizer.normalize(PromptText.evidenceText(hit.text()), Normalizer.Form.NFKC))
                        .flatMap(body -> COURSE_LITERAL.matcher(body).results())
                        .anyMatch(item -> expected.equals(canonicalLiteral(item.group())));
                if (!found) {
                    return Optional.of("technical literal does not appear in its cited evidence");
                }
                mask(remaining, literals.start(), literals.end());
            }
            withoutCitations = remaining.toString();
        }
        Optional<String> malformedGrouping = malformedGroupingProblem(withoutCitations);
        if (malformedGrouping.isPresent()) {
            return malformedGrouping;
        }
        // 扫描顺序很关键：先把日期/时间整体抽取并 mask（避免 2026-06-01 被拆成 2026、06、01
        // 三个裸数字），再抽取标识符并 mask（避免 A1/WiFi6 里的数字被当量值），最后才扫描数值。
        // 三类 token 都会在各自校验步骤中与同句引用的证据比对，互不重复计数。
        DateTimeExtraction temporal = extractDateTimes(withoutCitations);
        IdentifierExtraction identifiers = extractIdentifiers(temporal.masked());
        List<NumberOccurrence> numbers = occurrencesIn(identifiers.masked());
        if (temporal.tokens().isEmpty() && identifiers.identifiers().isEmpty()
                && numbers.isEmpty()) {
            return Optional.empty();
        }
        if (resolution.evidence().isEmpty()) {
            return Optional.of(
                    "sentence contains a number, identifier or date/time but no citation: "
                            + sentence.trim());
        }
        Optional<String> temporalProblem = verifyTemporal(temporal.tokens(), resolution.evidence());
        if (temporalProblem.isPresent()) {
            return temporalProblem;
        }
        Optional<String> identifierProblem = verifyIdentifiers(
                identifiers.identifiers(), resolution.evidence());
        if (identifierProblem.isPresent()) {
            return identifierProblem;
        }
        return verifyNumbers(numbers, resolution.evidence());
    }

    private static String canonicalLiteral(String literal) {
        String compact = literal.replaceAll("\\s+", "");
        if (compact.startsWith("第") && compact.endsWith("次")) {
            int digit = "一二三四五六七八九".indexOf(compact.charAt(1));
            if (digit >= 0) return "第" + (digit + 1) + "次";
        }
        return compact;
    }

    private static ReferenceResolution resolveReferences(String sentence,
                                                         Map<String, EvidenceHit> byNumber,
                                                         Set<EvidenceHit> cited) {
        List<EvidenceHit> evidence = new ArrayList<>();
        for (String reference : citationReferences(sentence)) {
            EvidenceHit hit = byNumber.get(reference);
            if (hit == null) {
                return new ReferenceResolution(List.of(), Optional.of(
                        "answer cites " + reference + " which is not eligible evidence"));
            }
            evidence.add(hit);
            cited.add(hit);
        }
        return new ReferenceResolution(evidence, Optional.empty());
    }

    private static Optional<String> verifyTemporal(List<DateTimeToken> tokens,
                                                   List<EvidenceHit> evidence) {
        if (tokens.isEmpty()) {
            return Optional.empty();
        }
        Set<String> allowed = evidenceDateTimeKeys(evidence);
        for (DateTimeToken token : tokens) {
            if (!allowed.contains(token.key())) {
                return Optional.of("date/time " + token.display()
                        + " does not appear in the evidence cited by its sentence");
            }
        }
        return Optional.empty();
    }

    private Optional<String> verifyNumbers(List<NumberOccurrence> numbers,
                                                  List<EvidenceHit> evidence) {
        if (numbers.isEmpty()) {
            return Optional.empty();
        }
        Set<NumberToken> allowed = evidenceTokens(evidence);
        for (NumberOccurrence number : numbers) {
            if (!number.unsupported().isEmpty()) {
                return Optional.of("number " + describe(number)
                        + " has an unsupported unit or currency: " + number.unsupported());
            }
            if (!grounded(number, allowed)) {
                return Optional.of("number " + describe(number)
                        + " does not appear in the evidence cited by its sentence");
            }
        }
        return Optional.empty();
    }

    private static Optional<String> verifyIdentifiers(List<String> identifiers,
                                                      List<EvidenceHit> evidence) {
        for (String identifier : identifiers) {
            if (identifier.length() > MAX_IDENTIFIER_LENGTH) {
                return Optional.of("identifier is too long: " + identifier);
            }
            if (!identifierAppearsIn(identifier, evidence)) {
                return Optional.of("identifier " + identifier
                        + " does not appear in the evidence cited by its sentence");
            }
        }
        return Optional.empty();
    }

    private static boolean identifierAppearsIn(String identifier, List<EvidenceHit> evidence) {
        for (EvidenceHit hit : evidence) {
            String text = Normalizer.normalize(
                    PromptText.evidenceText(hit.text()), Normalizer.Form.NFKC);
            if (containsIdentifier(text, identifier)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsIdentifier(String text, String identifier) {
        int from = 0;
        while (true) {
            int index = text.indexOf(identifier, from);
            if (index < 0) {
                return false;
            }
            int before = index - 1;
            int after = index + identifier.length();
            boolean leftBoundary = before < 0 || !Character.isLetterOrDigit(text.charAt(before));
            boolean rightBoundary = after >= text.length()
                    || !Character.isLetterOrDigit(text.charAt(after));
            if (leftBoundary && rightBoundary) {
                return true;
            }
            from = index + 1;
        }
    }

    private IdentifierExtraction extractIdentifiers(String text) {
        Matcher matcher = IDENTIFIER_TOKEN.matcher(text);
        StringBuilder masked = new StringBuilder(text);
        List<String> identifiers = new ArrayList<>();
        while (matcher.find()) {
            String token = matcher.group();
            if (isIdentifier(token)) {
                identifiers.add(token);
                mask(masked, matcher.start(), matcher.end());
            }
        }
        return new IdentifierExtraction(masked.toString(), List.copyOf(identifiers));
    }

    private boolean isIdentifier(String token) {
        if (!hasAsciiLetter(token) || !hasAsciiDigit(token)) {
            return false;
        }
        // Treat the algorithm name as an indivisible identifier, never a bare number.
        return (course && token.equals("BM25")) || !isNumericInterpretation(token);
    }

    private static boolean isNumericInterpretation(String token) {
        Matcher numberUnit = NUMBER_UNIT_TOKEN.matcher(token);
        if (numberUnit.matches()) {
            String unit = numberUnit.group(1);
            return isRecognizedUnit(unit) || isUppercaseCodeStyle(unit);
        }
        Matcher unitNumber = UNIT_NUMBER_TOKEN.matcher(token);
        if (unitNumber.matches()) {
            String unit = unitNumber.group(1);
            return isRecognizedUnit(unit) || isUppercaseCodeStyle(unit);
        }
        return false;
    }

    private static boolean isRecognizedUnit(String raw) {
        String unit = normalizeUnit(raw);
        return SUPPORTED_UNITS.contains(unit) || CURRENCY_CODES.contains(unit);
    }

    private static boolean isUppercaseCodeStyle(String raw) {
        if (raw.length() < 2 || raw.length() > 4) {
            return false;
        }
        for (int index = 0; index < raw.length(); index++) {
            char value = raw.charAt(index);
            if (value < 'A' || value > 'Z') {
                return false;
            }
        }
        return true;
    }

    private static boolean hasAsciiLetter(String token) {
        return token.chars().anyMatch(value -> isAsciiLetter((char) value));
    }

    private static boolean hasAsciiDigit(String token) {
        return token.chars().anyMatch(value -> value >= '0' && value <= '9');
    }

    private static Optional<String> malformedGroupingProblem(String text) {
        Set<Integer> validCommas = new HashSet<>();
        Matcher valid = VALID_GROUPED_NUMBER.matcher(text);
        while (valid.find()) {
            for (int index = valid.start(); index < valid.end(); index++) {
                char value = text.charAt(index);
                if (value == ',' || value == '，') {
                    validCommas.add(index);
                }
            }
        }
        for (int index = 1; index + 1 < text.length(); index++) {
            char value = text.charAt(index);
            if (!(value == ',' || value == '，')
                    || !Character.isDigit(text.charAt(index - 1))
                    || validCommas.contains(index)) {
                continue;
            }
            int next = index + 1;
            while (next < text.length() && isSpace(text.charAt(next))) {
                next++;
            }
            if (next < text.length() && Character.isDigit(text.charAt(next))) {
                return Optional.of("malformed grouping near " + text.substring(
                        Math.max(0, index - 1), Math.min(text.length(), index + 5)));
            }
        }
        return Optional.empty();
    }

    private static boolean containsNonAsciiDecimalDigit(String text) {
        return text.codePoints().anyMatch(codePoint ->
                codePoint > 127 && Character.isDigit(codePoint));
    }

    private static List<String> sentences(String normalizedAnswer) {
        List<String> fragments = new ArrayList<>();
        for (String fragment : SENTENCE_BREAK.split(normalizedAnswer)) {
            if (!fragment.isBlank()) {
                fragments.add(fragment.trim());
            }
        }
        return mergeCitationOnlyFragments(fragments);
    }

    private static List<String> mergeCitationOnlyFragments(List<String> fragments) {
        List<String> merged = new ArrayList<>();
        String pending = "";
        for (String fragment : fragments) {
            if (isCitationOnly(fragment)) {
                pending = pending.isEmpty() ? fragment : pending + " " + fragment;
                continue;
            }
            if (merged.isEmpty() || pending.isEmpty()) {
                merged.add(pending.isEmpty() ? fragment : pending + " " + fragment);
            } else {
                int last = merged.size() - 1;
                merged.set(last, merged.get(last) + " " + pending + " " + fragment);
            }
            pending = "";
        }
        if (!pending.isEmpty()) {
            if (merged.isEmpty()) {
                merged.add(pending);
            } else {
                int last = merged.size() - 1;
                merged.set(last, merged.get(last) + " " + pending);
            }
        }
        return merged;
    }

    private static boolean isCitationOnly(String fragment) {
        String remainder = CITATION.matcher(fragment).replaceAll("")
                .replaceAll("[\\s。；;！？!?.,、]", "");
        return remainder.isEmpty();
    }

    private static List<String> citationReferences(String sentence) {
        Matcher matcher = CITATION.matcher(sentence);
        List<String> references = new ArrayList<>();
        while (matcher.find()) {
            references.add("e" + matcher.group(1));
        }
        return references;
    }

    private static DateTimeExtraction extractDateTimes(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        List<DateTimeToken> tokens = new ArrayList<>();
        String masked = maskDates(DATE_DASH, normalized, tokens);
        masked = maskDates(DATE_SLASH, masked, tokens);
        masked = maskTimes(TIME, masked, tokens);
        return new DateTimeExtraction(masked, List.copyOf(tokens));
    }

    private static String maskDates(Pattern pattern, String text, List<DateTimeToken> tokens) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder masked = new StringBuilder(text);
        while (matcher.find()) {
            tokens.add(new DateTimeToken("date:" + Integer.parseInt(matcher.group(1)) + ":"
                    + Integer.parseInt(matcher.group(2)) + ":"
                    + Integer.parseInt(matcher.group(3)), matcher.group()));
            mask(masked, matcher.start(), matcher.end());
        }
        return masked.toString();
    }

    private static String maskTimes(Pattern pattern, String text, List<DateTimeToken> tokens) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder masked = new StringBuilder(text);
        while (matcher.find()) {
            tokens.add(new DateTimeToken("time:" + Integer.parseInt(matcher.group(1)) + ":"
                    + Integer.parseInt(matcher.group(2)), matcher.group()));
            mask(masked, matcher.start(), matcher.end());
        }
        return masked.toString();
    }

    private static void mask(StringBuilder text, int start, int end) {
        for (int index = start; index < end; index++) {
            text.setCharAt(index, ' ');
        }
    }

    private static Set<String> evidenceDateTimeKeys(List<EvidenceHit> evidence) {
        Set<String> keys = new HashSet<>();
        for (EvidenceHit hit : evidence) {
            for (DateTimeToken token : extractDateTimes(
                    PromptText.evidenceText(hit.text())).tokens()) {
                keys.add(token.key());
            }
        }
        return keys;
    }

    private List<NumberOccurrence> occurrencesIn(String text) {
        String normalized = normalizeForScanning(text);
        Matcher matcher = NUMBER.matcher(normalized);
        List<NumberOccurrence> occurrences = new ArrayList<>();
        int malformedUntil = -1;
        while (matcher.find()) {
            if (matcher.start() < malformedUntil) {
                continue;
            }
            UnitCandidate prefix = prefixCandidate(normalized, matcher.start());
            String canonical = canonicalNumber(matcher.group());
            if (prefix.isSupported()) {
                SignResult sign = signBeforePrefix(normalized, matcher.start());
                if (sign.isUnsupported()) {
                    occurrences.add(NumberOccurrence.unsupported(
                            canonical, sign.unsupported()));
                    continue;
                }
                if (sign.isNegative()) {
                    if (canonical.startsWith("-")) {
                        occurrences.add(NumberOccurrence.unsupported(
                                canonical, "conflicting signs"));
                        continue;
                    }
                    canonical = "-" + canonical;
                }
            }
            UnitCandidate suffix = suffixCandidate(normalized, matcher.end());
            int malformedEnd = malformedGroupingEnd(normalized, matcher.end());
            if (malformedEnd > malformedUntil) {
                malformedUntil = malformedEnd;
            }
            occurrences.add(combine(canonical, prefix, suffix));
        }
        return occurrences;
    }

    private static int malformedGroupingEnd(String text, int index) {
        if (index < text.length() && Character.isDigit(text.charAt(index))) {
            int end = index;
            while (end < text.length() && (Character.isDigit(text.charAt(end))
                    || text.charAt(end) == ',' || text.charAt(end) == '，')) {
                end++;
            }
            return end;
        }
        if (index + 1 < text.length()
                && (text.charAt(index) == ',' || text.charAt(index) == '，')
                && Character.isDigit(text.charAt(index + 1))) {
            int end = index + 1;
            while (end < text.length() && Character.isDigit(text.charAt(end))) {
                end++;
            }
            return end;
        }
        return -1;
    }

    private static String normalizeForScanning(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replace('−', '-')
                .replaceAll("负(?=\\s*[0-9])", "-");
    }

    private static NumberOccurrence combine(String value, UnitCandidate prefix,
                                            UnitCandidate suffix) {
        if (prefix.isUnsupported()) {
            return NumberOccurrence.unsupported(value, prefix.unsupported());
        }
        if (suffix.isUnsupported()) {
            return NumberOccurrence.unsupported(value, suffix.unsupported());
        }
        if (prefix.isSupported() && suffix.isSupported()
                && !prefix.unit().equals(suffix.unit())) {
            return NumberOccurrence.unsupported(value, prefix.unit() + "/" + suffix.unit());
        }
        String unit = prefix.isSupported() ? prefix.unit() : suffix.unit();
        boolean boundary = !prefix.isSupported() && suffix.boundary();
        return new NumberOccurrence(value, unit, "", boundary);
    }

    private static SignResult signBeforePrefix(String text, int numberStart) {
        int end = skipTrailingWhitespace(text, numberStart);
        int lettersStart = trailingAsciiLettersStart(text, end);
        if (lettersStart == end) {
            return SignResult.NONE;
        }
        int beforePrefixEnd = skipTrailingWhitespace(text, lettersStart);
        if (beforePrefixEnd == 0) {
            return SignResult.NONE;
        }
        int signIndex = beforePrefixEnd - 1;
        char signChar = text.charAt(signIndex);
        if (signChar != '-' && signChar != '+' && signChar != '负') {
            return SignResult.NONE;
        }
        if (signIndex > 0) {
            char previous = text.charAt(signIndex - 1);
            if (!Character.isWhitespace(previous)
                    && SENTENCE_PUNCTUATION.indexOf(previous) < 0) {
                return SignResult.unsupported(
                        "ambiguous sign before " + slice(text, lettersStart, end));
            }
        }
        return SignResult.of(signChar == '+' ? "+" : "-");
    }

    private static UnitCandidate prefixCandidate(String text, int numberStart) {
        int end = skipTrailingWhitespace(text, numberStart);
        if (end == 0) {
            return UnitCandidate.NONE;
        }
        String uppercaseCode = uppercaseCodePrefix(text, numberStart);
        if (!uppercaseCode.isEmpty()) {
            return UnitCandidate.unsupported(uppercaseCode);
        }
        boolean adjacent = end == numberStart;
        char last = text.charAt(end - 1);
        if (adjacent) {
            return adjacentPrefixCandidate(text, end, last);
        }
        // Across whitespace, currency symbols and exact currency words remain currency checks;
        // ordinary ASCII words must touch the number to be prefix units.
        if (isCurrencyOrPercent(last)) {
            return UnitCandidate.unsupported(String.valueOf(last));
        }
        if (isAsciiLetter(last)) {
            String letters = slice(text, trailingAsciiLettersStart(text, end), end);
            if (CURRENCY_CODES.contains(normalizeUnit(letters))) {
                return UnitCandidate.unsupported(letters);
            }
        }
        if (isHan(last)) {
            String han = slice(text, trailingHanStart(text, end), end);
            if (CURRENCY_WORDS.contains(han)) {
                return UnitCandidate.unsupported(han);
            }
        }
        return UnitCandidate.NONE;
    }

    private static String uppercaseCodePrefix(String text, int numberStart) {
        int end = skipTrailingWhitespace(text, numberStart);
        if (end == numberStart && end > 0 && isUppercaseAscii(text.charAt(end - 1))) {
            return "";
        }
        if (end > 0 && (text.charAt(end - 1) == ':' || text.charAt(end - 1) == '：')) {
            end = skipTrailingWhitespace(text, end - 1);
        }
        int start = end;
        while (start > 0 && isUppercaseAscii(text.charAt(start - 1))) {
            start--;
        }
        int length = end - start;
        if (length < 2 || length > 4) {
            return "";
        }
        boolean standalone = start == 0 || !Character.isLetterOrDigit(text.charAt(start - 1));
        return standalone ? slice(text, start, end) : "";
    }

    private static UnitCandidate adjacentPrefixCandidate(String text, int end, char last) {
        if (isCurrencyOrPercent(last)) {
            return UnitCandidate.unsupported(String.valueOf(last));
        }
        if (isAsciiLetter(last)) {
            int start = trailingAsciiLettersStart(text, end);
            return unitCandidate(slice(text, start, end));
        }
        if (isHan(last)) {
            String han = slice(text, trailingHanStart(text, end), end);
            return CURRENCY_WORDS.contains(han)
                    ? UnitCandidate.unsupported(han) : UnitCandidate.NONE;
        }
        if (Character.isLetter(last)) {
            int start = trailingLettersStart(text, end);
            return UnitCandidate.unsupported(slice(text, start, end));
        }
        return UnitCandidate.NONE;
    }

    private UnitCandidate suffixCandidate(String text, int startIndex) {
        if (startIndex < text.length() && Character.isDigit(text.charAt(startIndex))) {
            return UnitCandidate.unsupported(
                    "malformed grouping near " + slice(text, startIndex, startIndex + 1));
        }
        int start = skipLeadingWhitespace(text, startIndex);
        if (start >= text.length()) {
            return UnitCandidate.BARE;
        }
        char first = text.charAt(start);
        // A prose qualification following a course metric is not a quantity suffix.
        if (course && first == '(' && (text.startsWith("(具体以", start)
                || text.startsWith("(仅供参考)", start) || text.startsWith("(以实际", start))) {
            return UnitCandidate.BARE;
        }
        if (isMalformedGrouping(text, start)) {
            return UnitCandidate.unsupported(
                    "malformed grouping near " + slice(text, start, start + 2));
        }
        if (isCurrencyOrPercent(first)) {
            return UnitCandidate.unsupported(String.valueOf(first));
        }
        if (Character.isDigit(first)) {
            return UnitCandidate.NONE;
        }
        if (isAsciiLetter(first)) {
            int end = leadingAsciiLettersEnd(text, start);
            return unitCandidate(slice(text, start, end));
        }
        if (isHan(first)) {
            return hanUnitCandidate(text, start);
        }
        if (Character.isLetter(first)) {
            int end = leadingLettersEnd(text, start);
            return UnitCandidate.unsupported(slice(text, start, end));
        }
        if (isSentencePunctuation(first)) {
            return UnitCandidate.BARE;
        }
        return UnitCandidate.unsupported(String.valueOf(first));
    }

    private static boolean isMalformedGrouping(String text, int commaIndex) {
        char ch = text.charAt(commaIndex);
        if (ch != ',' && ch != '，') {
            return false;
        }
        return commaIndex + 1 < text.length()
                && Character.isDigit(text.charAt(commaIndex + 1));
    }

    private UnitCandidate hanUnitCandidate(String text, int start) {
        int end = leadingHanEnd(text, start);
        String han = slice(text, start, end);
        String currency = longestCurrencyWordPrefix(han);
        if (currency != null) {
            return UnitCandidate.supported(currency);
        }
        String unit = supportedHanUnit(han);
        return unit.isEmpty() ? UnitCandidate.unsupported(han) : UnitCandidate.supported(unit);
    }

    private static String longestCurrencyWordPrefix(String han) {
        String best = null;
        for (String word : CURRENCY_WORDS) {
            if (han.startsWith(word) && (best == null || word.length() > best.length())) {
                best = word;
            }
        }
        return best;
    }

    private static UnitCandidate unitCandidate(String raw) {
        String unit = normalizeUnit(raw);
        return SUPPORTED_UNITS.contains(unit)
                ? UnitCandidate.supported(unit) : UnitCandidate.unsupported(raw);
    }

    private String supportedHanUnit(String han) {
        // Capacity needs its own unit. Do not accept 人次, 人天 or a currency as a head count.
        if (han.equals("人")) return "人";
        if (han.startsWith("个工作日")) {
            return "工作日";
        }
        if (han.startsWith("个小时")) {
            return "小时";
        }
        if (han.startsWith("个月")) {
            return "月";
        }
        if (course) {
            for (String unit : COURSE_UNITS) {
                if (han.startsWith(unit)) return unit;
            }
        }
        for (String unit : HAN_UNITS) {
            if (han.startsWith(unit)) {
                return unit;
            }
        }
        return "";
    }

    private static String normalizeUnit(String unit) {
        if (unit.isEmpty() || unit.charAt(0) < 128) {
            return unit.toUpperCase(Locale.ROOT);
        }
        return unit;
    }

    private static boolean grounded(NumberOccurrence number, Set<NumberToken> allowed) {
        for (NumberToken candidate : allowed) {
            if (number.value().equals(candidate.value())
                    && number.unit().equals(candidate.unit())) {
                return true;
            }
        }
        return false;
    }

    private Set<NumberToken> evidenceTokens(List<EvidenceHit> evidence) {
        Set<NumberToken> allowed = new HashSet<>();
        for (EvidenceHit hit : evidence) {
            // 证据侧使用与生成器相同的截断视图 PromptText.evidenceText，确保模型没看到的内容
            // （被截断的尾部）不能成为数字佐证来源。
            String evidenceText = PromptText.evidenceText(hit.text());
            if (course) {
                evidenceText = CALL.matcher(evidenceText).replaceAll(match ->
                        Matcher.quoteReplacement(ARGUMENT.matcher(match.group()).replaceAll("; ")));
            }
            if (malformedGroupingProblem(evidenceText).isPresent()) {
                continue;
            }
            // Date/time components and identifiers are verified as whole tokens, not loose numbers.
            DateTimeExtraction temporal = extractDateTimes(evidenceText);
            IdentifierExtraction identifiers = extractIdentifiers(temporal.masked());
            for (NumberOccurrence occurrence : occurrencesIn(identifiers.masked())) {
                if (!occurrence.unsupported().isEmpty()) {
                    continue;
                }
                if (occurrence.unit().isEmpty() && !occurrence.boundary()) {
                    continue;
                }
                allowed.add(new NumberToken(occurrence.value(), occurrence.unit()));
            }
        }
        return allowed;
    }

    /**
     * 把数值 token 归一化为比较用标准形，使 1,200 与 1 200、06 与 6、30.0 与 30 等价：
     * 去掉分组逗号/空白、整数部分前导零、小数部分尾随零，并把 -0 归一为 0。
     * 正号被丢弃（+5 与 5 相同），负号保留。
     */
    private static String canonicalNumber(String token) {
        String compact = token.replaceAll("[\\s\\x{00A0}\\x{202F}]+", "");
        String sign = compact.startsWith("-") ? "-" : "";
        String unsigned = compact.startsWith("-") || compact.startsWith("+")
                ? compact.substring(1) : compact;
        String value = sign + canonicalMagnitude(unsigned);
        return "-0".equals(value) ? "0" : value;
    }

    private static String canonicalMagnitude(String token) {
        int dot = token.indexOf('.');
        String integerPart = dot < 0 ? token : token.substring(0, dot);
        String integer = stripLeadingZeros(integerPart.replace(",", "").replace("，", ""));
        if (dot < 0) {
            return integer;
        }
        String fraction = stripTrailingZeros(token.substring(dot + 1));
        return fraction.isEmpty() ? integer : integer + "." + fraction;
    }

    private static String stripLeadingZeros(String digits) {
        int start = 0;
        while (start < digits.length() - 1 && digits.charAt(start) == '0') {
            start++;
        }
        return digits.substring(start);
    }

    private static String stripTrailingZeros(String digits) {
        int end = digits.length();
        while (end > 0 && digits.charAt(end - 1) == '0') {
            end--;
        }
        return digits.substring(0, end);
    }

    private static boolean isSpace(char value) {
        return Character.isWhitespace(value) || value == (char) 0x00A0 || value == (char) 0x202F;
    }

    private static int skipLeadingWhitespace(String text, int start) {
        int index = start;
        while (index < text.length() && isSpace(text.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int skipTrailingWhitespace(String text, int end) {
        int index = end;
        while (index > 0 && isSpace(text.charAt(index - 1))) {
            index--;
        }
        return index;
    }

    private static int leadingAsciiLettersEnd(String text, int start) {
        int end = start;
        while (end < text.length() && isAsciiLetter(text.charAt(end))) {
            end++;
        }
        return end;
    }

    private static int trailingAsciiLettersStart(String text, int end) {
        int start = end;
        while (start > 0 && isAsciiLetter(text.charAt(start - 1))) {
            start--;
        }
        return start;
    }

    private static int leadingHanEnd(String text, int start) {
        int end = start;
        while (end < text.length() && isHan(text.charAt(end))) {
            end++;
        }
        return end;
    }

    private static int trailingHanStart(String text, int end) {
        int start = end;
        while (start > 0 && isHan(text.charAt(start - 1))) {
            start--;
        }
        return start;
    }

    private static int leadingLettersEnd(String text, int start) {
        int end = start;
        while (end < text.length() && Character.isLetter(text.charAt(end))) {
            end++;
        }
        return end;
    }

    private static int trailingLettersStart(String text, int end) {
        int start = end;
        while (start > 0 && Character.isLetter(text.charAt(start - 1))) {
            start--;
        }
        return start;
    }

    private static String slice(String text, int start, int end) {
        return start >= end ? "" : text.substring(start, end);
    }

    private static boolean isAsciiLetter(char value) {
        return (value >= 'A' && value <= 'Z') || (value >= 'a' && value <= 'z');
    }

    private static boolean isUppercaseAscii(char value) {
        return value >= 'A' && value <= 'Z';
    }

    private static boolean isHan(char value) {
        return Character.UnicodeScript.of(value) == Character.UnicodeScript.HAN;
    }

    private static boolean isCurrencyOrPercent(char value) {
        return value == '%' || Character.getType(value) == Character.CURRENCY_SYMBOL;
    }

    private static boolean isSentencePunctuation(char value) {
        return SENTENCE_PUNCTUATION.indexOf(value) >= 0;
    }

    private static String describe(NumberOccurrence number) {
        return number.unit().isEmpty()
                ? number.value()
                : number.value() + " " + number.unit();
    }
}
