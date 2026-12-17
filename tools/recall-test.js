#!/usr/bin/env node
/* Recall test — does what a character should know still reach the model
 * after a long conversation?
 *
 *   node tools/recall-test.js            (needs Playwright + Chromium)
 *
 * It loads app/index.html, replaces the language model with a stand-in, and
 * plays a 240-message conversation spread over twelve story days. Planted in
 * it: a fact about the user, a fact the character says about themselves, a
 * fact that later changes, a promise that is later kept, a dated plan, a
 * notable event, a sick spell and a calendar date — buried under ~150 filler
 * memories so nothing survives by simply being recent.
 *
 * The stand-in summariser deliberately keeps NOTHING, so every check below
 * passes only if the memory system itself carries the fact. This tests the
 * plumbing (is it stored, corrected, retrieved, and in the prompt?) — not
 * whether a particular model then uses it well.
 *
 * Exit code 0 = every check passed. Prints the prompt size at the end.
 */
const path = require("path");
const { chromium } = require("playwright");

(async () => {
  const browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  const errors = [];
  page.on("pageerror", e => errors.push(e.message));
  await page.goto("file://" + path.resolve(__dirname, "../app/index.html"));
  await page.waitForTimeout(600);

  const out = await page.evaluate(async () => {
    const tick = (ms) => new Promise(r => setTimeout(r, ms || 0));
    const results = [];
    const check = (name, ok, detail) => results.push({ name, ok: !!ok, detail: detail || "" });

    /* ---------- the stand-in model ---------- */
    window.useLLM = () => true;
    window.ensureEngine = (cb) => cb(null, REMOTE);
    const numbered = (q, head) => {
      const m = q.match(new RegExp(head + ":\\n([\\s\\S]*?)\\n\\n"));
      return m ? m[1].split("\n") : [];
    };
    const findNo = (lines, needle) => {
      const l = lines.find(x => x.toLowerCase().includes(needle));
      return l ? [parseInt(l, 10)] : [];
    };
    let memCalls = 0, sumCalls = 0;
    window.completeOnce = (engine, msgs, maxTok, cb) => {
      const q = msgs[msgs.length - 1].content, sys = msgs[0].content;
      if (/^You compress roleplay chat history/.test(sys)) { sumCalls++; return setTimeout(() => cb(null, "They chatted."), 0); }
      if (!/^You keep the long-term memory/.test(q)) return setTimeout(() => cb(null, "keep"), 0);
      memCalls++;
      const ex = q.slice(q.indexOf("Exchange:\n"));
      const r = { about_them: [], about_me: [], outdated: [], plans: [], done: [], today: "" };
      const has = (t) => ex.includes(t);
      if (has("PLANT-SISTER")) r.about_them.push("Their sister Erin is moving to Lisbon in the spring");
      if (has("PLANT-JOB1")) r.about_them.push("They work at the Harbour bakery");
      if (has("PLANT-JOB2")) {
        r.about_them.push("They left the bakery and now work at Northside Books");
        r.outdated = findNo(numbered(q, "Already remembered"), "work at the harbour bakery");
      }
      if (has("PLANT-BOSS")) r.about_me.push("My boss is called Dave and he micromanages everything");
      if (has("PLANT-RECIPE")) r.plans.push({ what: "I said I'd send them my lasagne recipe", when: "" });
      if (has("PLANT-GOTRECIPE")) r.done = findNo(numbered(q, "Still open"), "lasagne");
      const dm = ex.match(/PLANT-TEST (\d{4}-\d{2}-\d{2})/);
      if (dm) r.plans.push({ what: "They have their driving test", when: dm[1] });
      if (has("PLANT-ARGUE")) r.today = "We argued about cancelling the Cornwall trip and then made up.";
      /* filler: something forgettable from most exchanges, so the store fills */
      const fm = ex.match(/filler (\d+)/g);
      if (fm) {
        const n = fm[fm.length - 1].split(" ")[1];
        r.about_them.push("They mentioned errand number " + n + " involving parcel " + (n * 7));
        if (n % 3 === 0) r.about_me.push("I once visited town number " + n + " by coach");
      }
      setTimeout(() => cb(null, JSON.stringify(r)), 0);
    };

    /* ---------- a clean stage ---------- */
    const ch = S.chars[0], id = ch.id, convo = getConvo(id);
    S.msgs[id] = []; S.mems[id] = []; delete S.sums[id]; S.memts = {};
    S.profile = S.profile || {}; S.profile.name = "Sam";
    ch.routine = "weekdays 09:00-17:00 | at work | busy\ndaily 23:00-07:00 | asleep | asleep";
    ch.events = []; ch.life = []; ch.lifeOn = false; delete ch.lifeLogT; delete ch.lifeDay; ch.calWritten = true;
    const day0 = new Date(2027, 2, 1, 18, 0).getTime();          // Mon 1 March 2027, 6pm
    S.clock = { mode: "manual", t: day0 };
    const iso = (t) => ymd(new Date(t));
    const testDay = iso(day0 + 20 * 864e5);

    const plants = {
      4:   ["me",   "PLANT-SISTER my sister Erin is moving to Lisbon in the spring"],
      9:   ["them", "PLANT-BOSS ugh, my boss Dave micromanages everything"],
      20:  ["me",   "PLANT-JOB1 I work at the Harbour bakery by the way"],
      30:  ["them", "PLANT-RECIPE I'll send you my lasagne recipe, promise"],
      40:  ["me",   "PLANT-TEST " + testDay + " my driving test got booked"],
      60:  ["me",   "PLANT-ARGUE fine, we keep the Cornwall trip. sorry I snapped"],
      150: ["me",   "PLANT-JOB2 I quit the Harbour bakery, I'm at Northside Books now"],
      200: ["me",   "PLANT-GOTRECIPE got the lasagne recipe, thank you!"],
    };
    const flush = async () => { for (let i = 0; i < 40 && (Object.keys(MEMBUSY).some(k => MEMBUSY[k]) || SUMBUSY[id]); i++) await tick(2); await tick(2); };
    let midThreadOpen = null;

    for (let i = 0; i < 240; i++) {
      const who = plants[i] ? plants[i][0] : (i % 2 ? "them" : "me");
      const text = plants[i] ? plants[i][1] : "filler " + i + " just chatting about nothing much";
      S.clock.t = day0 + Math.floor(i / 20) * 864e5 + (i % 20) * 6 * 6e4;   // 20 messages a day
      if (i === 10) ch.life.push({ id: "l1", text: "sick with a cold", replace: "home sick in bed", from: storyNow(), until: storyNow() + 30 * 36e5, rnd: true });
      if (i === 45) ch.events.push({ id: "e1", title: "dentist appointment", date: iso(storyNow() + 864e5), from: "10:00", to: "11:00", state: "busy", yearly: false });
      pushMsg(id, who, text, id);
      rollLife(ch);
      if (who === "me") { scheduleMemory(convo, ch, i % 4 === 2); scheduleSummarize(convo); await flush(); }
      if (i === 100) midThreadOpen = memoryBlocks(ch, convo).todo.includes("lasagne");
    }
    await flush();

    /* ---------- what reaches the prompt now? ---------- */
    const ask = (question) => {
      pushMsg(id, "me", question, id);
      const msgs = buildMessages(ch, convo);
      S.msgs[id].pop();
      return msgs;
    };
    /* the instructions are split either side of the conversation */
    const sysOf = (msgs) => msgs.filter(m => m.role === "system").map(m => m.content).join("\n");
    const all = S.mems[id];
    const kinds = { fact: 0, self: 0, day: 0, todo: 0 };
    all.forEach(m => kinds[m.k === "self" ? "self" : m.k === "day" ? "day" : m.k === "todo" ? "todo" : "fact"]++);

    check("store filled well past what one prompt carries", kinds.fact > MEM_SEND && kinds.self > SELF_SEND,
      kinds.fact + " facts, " + kinds.self + " self-facts, " + kinds.day + " diary lines, " + kinds.todo + " open threads");
    check("history really was summarised away", (S.sums[id] && histWindow(convo).length <= HIST_HARD) && sumCalls > 3,
      sumCalls + " summariser passes; window holds " + histWindow(convo).length + " of 240 messages");

    let p = sysOf(ask("how's my sister getting on with the move to Lisbon?"));
    check("old fact about the user resurfaces when mentioned (236 messages later)", p.includes("Erin is moving to Lisbon"));
    check("  …and carries the date it was learned", /Erin is moving to Lisbon[^\n]*\(1 Mar\)/.test(p));

    p = sysOf(ask("is your boss still micromanaging everything?"));
    check("the character's own established fact resurfaces", p.includes("My boss is called Dave"));

    p = sysOf(ask("guess what happened at work today"));
    check("corrected fact: the new one is there", p.includes("Northside Books"));
    check("corrected fact: the old one is gone from the store", !all.some(m => /work at the Harbour bakery/.test(m.text)));

    check("promise was an open thread while it was open (message 100)", midThreadOpen === true);
    check("promise closed once kept", !memoryBlocks(ch, convo).todo.includes("lasagne") && !all.some(m => m.k === "todo" && /lasagne/.test(m.text)));

    check("dated plan went onto the calendar", ch.events.some(ev => ev.date === testDay && /driving test/.test(ev.title)));
    S.clock.t = new Date(testDay + "T12:00:00").getTime() - 3 * 864e5;
    check("  …and comes up by itself three days before", lifeBlock(ch).includes("driving test"));
    S.clock.t = day0 + 11 * 864e5 + 19 * 6 * 6e4;

    p = sysOf(ask("do you still want to do the Cornwall trip?"));
    check("notable event is in the diary and resurfaces", /Thu 4 Mar: We argued about cancelling the Cornwall trip/.test(p));

    check("ended sick spell was written to the diary", all.some(m => m.k === "day" && /was sick with a cold/.test(m.text)));
    check("passed calendar date was written to the diary", all.some(m => m.k === "day" && /dentist appointment/.test(m.text)));

    const g = { id: "g-test", grp: true, name: "Test group", members: [id] };
    S.groups.push(g); S.msgs[g.id] = [];
    const gb = memoryBlocks(ch, g);
    S.groups.pop(); delete S.msgs[g.id];
    check("private diary and threads stay out of a group chat", !/Cornwall/.test(gb.diary) && !/lasagne/.test(gb.todo));

    const msgs = ask("what are you up to?");
    ctxLog(ch, msgs);
    const line = LOGS.filter(l => l.g === "ctx").pop().m;
    const tokens = parseInt((line.match(/≈(\d+) tokens/) || [])[1], 10);
    check("prompt stays under the large-prompt line (" + CTX_WARN + " tokens)", tokens < CTX_WARN, tokens + " tokens");
    return { results, line, memCalls };
  });

  let failed = 0;
  out.results.forEach(r => {
    if (!r.ok) failed++;
    console.log((r.ok ? "PASS  " : "FAIL  ") + r.name + (r.detail ? "  — " + r.detail : ""));
  });
  console.log("\n" + out.memCalls + " memory passes. Final prompt:\n  " + out.line.replace(/\n\s*/g, "\n  "));
  if (errors.length) { console.log("\nPage errors:", errors); failed++; }
  console.log(failed ? "\n" + failed + " check(s) failed" : "\nAll checks passed");
  await browser.close();
  process.exit(failed ? 1 : 0);
})();
