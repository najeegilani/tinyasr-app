package io.github.najeegilani.voicetyping;
import java.util.*;
/** Plain Java: javac the two classes with this file, then run it. */
public class DictionaryTest {
    static int bad;
    static void eq(Object a, Object b, String what) { if (!String.valueOf(a).equals(String.valueOf(b))) { bad++; System.out.println("FAIL " + what + ": got [" + a + "] want [" + b + "]"); } }
    static String fix(Dictionary d, String dictated, String... states) {
        Corrections c = new Corrections(d);
        List<Corrections.Fix> all = new ArrayList<>(c.writing(dictated));
        all.addAll(c.field(dictated));
        for (String s : states) all.addAll(c.field(s));
        all.addAll(c.finish());
        StringBuilder b = new StringBuilder();
        for (Corrections.Fix f : all) b.append(f.heard).append('>').append(f.written).append(';');
        return b.toString();
    }
    public static void main(String[] x) {
        Dictionary d = new Dictionary();
        eq(fix(d, "ask grog pot about it", "ask grokbot about it"), "grog pot>grokbot;", "the example");
        eq(fix(d, "grog pot", "grokbot is great"), "grog pot>grokbot;", "typed more after");
        eq(fix(d, "grog pot", "grog po", "grog ", "g", "", "g", "grok", "grokbot"), "grog pot>grokbot;", "erased letter by letter");
        eq(fix(d, "ask grog pot", "ask grokbot", ""), "grog pot>grokbot;", "corrected then sent");
        eq(fix(d, "see you tomorrow", "see you today"), "", "change of mind");
        eq(fix(d, "see you tomorrow", ""), "", "sent as is");
        eq(fix(d, "see you", "see you at five"), "", "insert");
        eq(fix(d, "call grog pot now", "call now"), "", "delete");
        eq(fix(d, "najee", "Najee"), "", "capital at start");
        eq(fix(d, "ask najee", "ask Najee"), "najee>Najee;", "name capital");
        eq(fix(d, "I met jon and sara", "I met John and Sarah"), "jon>John;sara>Sarah;", "two");
        eq(fix(d, "grog pot.", "grokbot."), "grog pot>grokbot;", "punctuation");
        eq(fix(d, "میرا نام نجی ہے", "میرا نام ناجی ہے"), "نجی>ناجی;", "urdu");
        Corrections c = new Corrections(d);
        c.writing("hello"); c.field("old grog hello");
        c.field("old grok hello");
        eq(c.finish().size(), 0, "undictated text is not learned");

        eq(d.learn("grog pot", "grokbot") != null, true, "active at once");
        eq(d.apply("ask grog pot, and Grog pot. grogpot"), "ask grokbot, and Grokbot. grokbot", "apply");
        eq(d.apply("grog, pot"), "grog, pot", "not across comma");
        Dictionary.Stream s = d.new Stream();
        eq(s.feed("ask grog"), "ask", "held");
        eq(s.feed("pot today"), "grokbot today", "joined");
        eq(s.feed("a grog"), "a", "held 2");
        eq(s.rest(), "grog", "rest");
        eq(d.learn("there", "their"), null, "everyday waits");
        eq(d.apply("there"), "there", "waiting");
        eq(d.learn("there", "their") != null, true, "second time");
        eq(d.apply("there"), "their", "active");
        eq(d.learn("their", "there"), null, "taken back");
        eq(d.apply("there their"), "there their", "forgotten");
        Dictionary e = new Dictionary(); e.load(d.save());
        eq(e.apply("grog pot"), "grokbot", "saved");
        e.add("  ", "x"); e.add("get hub", "GitHub");
        eq(e.apply("Get hub"), "GitHub", "added");
        e.remove("get hub"); eq(e.apply("get hub"), "get hub", "removed");
        System.out.println(bad == 0 ? "all pass" : bad + " failed");
    }
}
