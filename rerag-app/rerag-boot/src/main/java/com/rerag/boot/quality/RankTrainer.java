package com.rerag.boot.quality;

import java.text.Normalizer;
import java.util.*;
import static com.rerag.boot.quality.QualityStore.require;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;

/** Local pairwise logistic regression. No text or trace identifiers in the serialized model. */
final class RankTrainer {
    record Example(String question, String positive, String negative) {}
    record Model(double recall, double phrase, double precision, double density) {
        double score(double[] v) {
            return recall*v[0] + phrase*v[1] + precision*v[2] + density*v[3];
        }

        double adjustment(String question, String passage) {
            return .15*Math.tanh(score(features(question,passage)));
        }
    }
    record Report(int groups, int baseline, int random, int hard, int regressions, Model weights) {
        // A cross-validation result only qualifies for a limited trial.
        public int ceiling() {
            return groups>=40 && hard>baseline && hard>random && regressions==0 ? 10 : 0;
        }
    }
    private record Pair(double[] hard, double[] random) {}
    private static final Model BASE = new Model(.5,.5,0,0);

    private static String clean(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]","");
    }

    private static Set<String> grams(String text, int n) {
        Set<String> words=new HashSet<>();
        for (int i=0;i+n<=text.length();i++) words.add(text.substring(i,i+n));
        return words;
    }

    private static double[] features(String question, String passage) {
        String q=clean(question), p=clean(passage);
        var chars=grams(p,1);
        var phrases=grams(p,2);
        int size=chars.size(), total=phrases.size();
        var query=grams(q,1);
        var sequences=grams(q,2);
        chars.retainAll(query);
        phrases.retainAll(sequences);
        return new double[]{chars.size()/(double)Math.max(1,query.size()),
                phrases.size()/(double)Math.max(1,sequences.size()),
                chars.size()/(double)Math.max(1,size),phrases.size()/(double)Math.max(1,total)};
    }

    private static double[] delta(Example e, String other) {
        var v=features(e.question(),e.positive());
        var w=features(e.question(),other);
        for (int i=0;i<v.length;i++) v[i]-=w[i];
        return v;
    }

    private static Model fit(List<Pair> pairs, boolean random) {
        double[] weights=new double[4];
        for (int epoch=0;epoch<60;epoch++) {
            double[] gradient=new double[4];
            for (Pair row:pairs) {
                double[] v=random ? row.random() : row.hard();
                double dot=0;
                for (int j=0;j<v.length;j++) dot+=weights[j]*v[j];
                double loss=1/(1+Math.exp(dot));
                for (int j=0;j<v.length;j++) gradient[j]+=loss*v[j];
            }
            for (int j=0;j<4;j++) weights[j]+=.4*(gradient[j]/pairs.size()-.05*weights[j]);
        }
        return new Model(weights[0],weights[1],weights[2],weights[3]);
    }

    // Draw from training negatives only. Never use the held-out question as a donor.
    private static List<Pair> fold(List<Example> train,Map<Example,Map<String,double[]>> memo) {
        Random rng=new Random(5001);
        var pairs=new ArrayList<Pair>();
        for (Example e:train) {
            var others=train.stream().filter(row -> row!=e && !row.negative().equals(e.positive())).toList();
            String random=others.isEmpty() ? e.negative() : others.get(rng.nextInt(others.size())).negative();
            var cache=memo.computeIfAbsent(e,ignored -> new HashMap<>());
            pairs.add(new Pair(cache.computeIfAbsent(e.negative(),text -> delta(e,text)),
                    cache.computeIfAbsent(random,text -> delta(e,text))));
        }
        return pairs;
    }

    static Report train(List<Example> input) {
        // Equal weight per normalized question. Reject conflicting duplicates.
        Map<String,Example> groups=new TreeMap<>();
        for (Example e:input) {
            String key=clean(e.question());
            require(!key.isBlank() && !clean(e.positive()).equals(clean(e.negative())),UNPROCESSABLE_ENTITY);
            Example old=groups.putIfAbsent(key,e);
            require(old==null || (old.positive().equals(e.positive()) && old.negative().equals(e.negative())),
                    UNPROCESSABLE_ENTITY);
        }
        var data=List.copyOf(groups.values());
        require(data.size()>=4 && data.size()<=100,UNPROCESSABLE_ENTITY);
        // Reuse only deterministic feature differences. Each fold fits independent weights.
        Map<Example,Map<String,double[]>> memo=new HashMap<>();
        int base=0, random=0, hard=0, regressions=0;
        for (Example e:data) {
            var training=fold(data.stream().filter(row -> row!=e).toList(),memo);
            var held=delta(e,e.negative());
            boolean before=BASE.score(held)>0;
            boolean after=fit(training,false).score(held)>0;
            if (before) base++;
            if (after) hard++;
            if (fit(training,true).score(held)>0) random++;
            if (before && !after) regressions++;
        }
        return new Report(data.size(),base,random,hard,regressions,fit(fold(data,memo),false));
    }
}
