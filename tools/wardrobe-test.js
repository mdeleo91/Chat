#!/usr/bin/env node
/* Wardrobe test: loads app/index.html in jsdom, stands in for the text and
 * picture models, and walks a character through story days: what the
 * wardrobe writer parses, which occasion each hour calls for, that an outfit
 * holds until it is time to change, that a picture is dressed in it, that a
 * described outfit wins and is then held, and the editor and profile.
 *
 *   npm install jsdom && node tools/wardrobe-test.js [app/index.html]
 */
const fs = require("fs");
const { JSDOM } = require("jsdom");
const html = fs.readFileSync(process.argv[2] || require("path").resolve(__dirname, "../app/index.html"), "utf8");
const errors = [];
const dom = new JSDOM(html, { runScripts: "dangerously", pretendToBeVisual: true, url: "https://example.test/",
  beforeParse(w){
    w.fetch = () => Promise.reject(new Error("no network in test"));
    w.matchMedia = () => ({matches: false, addListener(){}, removeListener(){}, addEventListener(){}, removeEventListener(){}});
    w.HTMLCanvasElement.prototype.getContext = () => null;
    w.confirm = () => true; w.alert = () => {};
    w.addEventListener("error", e => errors.push(e.message));
  }});
const w = dom.window;
const res = []; const check = (n, ok, d) => res.push({n, ok: !!ok, d: d || ""});
setTimeout(async () => {
  try {
    check("app loads without errors", !errors.length, errors.join(" | "));
    let NOW = new Date(2026, 11, 7, 6, 30).getTime();      // Monday 7 Dec 2026, 06:30 local
    w.STORY_ASOF = 0; w.storyNow = () => NOW;
    w.useLLM = () => true; w.xaiReady = () => true; w.glmReady = () => true;
    let seen = null;
    w.grokSee = (refs, prompt, n, cb) => { seen = prompt; setTimeout(() => cb("cropped cream cable-knit sweater, high-waisted light-wash mom jeans, white sneakers, small gold hoops"), 5); };
    const lines = [
      "casual | mid | cropped cream cable-knit sweater, high-waisted light-wash mom jeans, white sneakers, small gold hoops | errands, cafe",
      "sleep | light | pale blue cotton pajama shorts set with white piping | bed",
      "sleep | warm | grey flannel pajama pants and an oversized faded college tee | bed, cold",
      "lounge,sleep | mid | oversized lavender hoodie, black bike shorts, fluffy socks | home",
      "lounge | warm | cream knit loungewear set and slippers | home, cozy",
      "casual | light | white linen button-up over a black tank, denim shorts, tan sandals | beach, brunch",
      "casual | warm | camel wool coat over a black turtleneck, dark jeans, chelsea boots | rainy, cold",
      "work | mid | navy blazer, white silk blouse, tailored black trousers, loafers | office, meeting",
      "work | warm | charcoal sweater dress with black tights and ankle boots | office",
      "active | light | black sports bra, high-waisted grey leggings, running shoes | gym, run",
      "swim | light | emerald one-piece swimsuit with a sheer cover-up | beach, pool",
      "out | mid | black satin slip dress, strappy heels, gold necklace | date, dinner",
      "out | mid | sequin silver mini skirt, black bodysuit, leather jacket, ankle boots | club, drinks, bar",
      "formal | mid | floor-length dusty rose chiffon gown, nude heels | wedding, gala"];
    w.completeOnce = (eng, msgs, n, cb) => setTimeout(() => cb(null, lines.join("\n")), 5);
    const ch = w.getChar(w.S.chars[0].id);
    ch.routine = ["weekdays 06:00-07:45 | waking up, coffee, getting ready | free",
      "weekdays 07:45-08:30 | commuting to work | free",
      "weekdays 08:30-17:00 | at work at the office | busy",
      "weekdays 17:15-18:30 | workout at the gym | free",
      "mon,tue,wed,thu 18:30-23:00 | relaxing at home | free",
      "fri 19:30-23:59 | drinks at a bar with friends | free",
      "daily 23:00-06:00 | sleeping | asleep",
      "weekends 09:00-12:00 | slow morning at home | free",
      "weekends 12:00-19:00 | out running errands and seeing friends | free",
      "weekends 19:00-23:00 | relaxing at home | free"].join("\n");
    delete ch.home; ch.events = []; ch.life = []; delete ch.late; delete ch.fp;
    /* 1. writing the wardrobe */
    const items = await new Promise((res, rej) => w.writeWardrobe(Object.assign({}, ch, {fashion: "cozy knits, denim"}), ["data:image/png;base64,AAA"], (e, it) => e ? rej(e) : res(it)));
    check("wardrobe written and parsed", items.length === lines.length, items.length + " items");
    check("first outfit is the one from their pictures", items[0].ref && /cable-knit/.test(items[0].desc), items[0].desc);
    check("occasions parsed", items[3].occ.join() === "lounge,sleep" && items[9].occ.join() === "active");
    check("no wardrobe means no outfit and no prompt line", w.currentOutfit(ch) === null && w.wearingBlock(ch) === "");
    ch.wardrobe = items; delete ch.outfit; ch.worn = [];
    /* 2. a day, every 15 minutes: Monday 06:30 to Tuesday 07:30 */
    const log = []; let changes = 0, prev = null;
    for (let t = NOW; t <= new Date(2026, 11, 8, 7, 30).getTime(); t += 15 * 6e4) {
      NOW = t;
      const occ = w.occasionNow(ch), o = w.currentOutfit(ch);
      if (!prev || prev.desc !== o.desc) { changes++; log.push(new Date(t).toTimeString().slice(0, 5) + " " + occ + ": " + o.desc.slice(0, 50)); }
      prev = o;
    }
    console.log("Monday:\n  " + log.join("\n  "));
    const occAt = (y, m, d, h, mi) => { NOW = new Date(y, m, d, h, mi).getTime(); return w.occasionNow(ch); };
    check("first thing in the morning is sleepwear", occAt(2026, 11, 7, 6, 30) === "sleep");
    check("commute and office are work", occAt(2026, 11, 7, 8, 0) === "work" && occAt(2026, 11, 7, 11, 0) === "work");
    check("gym is active", occAt(2026, 11, 7, 17, 30) === "active");
    check("evening at home is lounge", occAt(2026, 11, 7, 20, 0) === "lounge");
    check("asleep is sleep", occAt(2026, 11, 7, 23, 30) === "sleep");
    check("Friday night drinks is going out", occAt(2026, 11, 11, 21, 0) === "out");
    check("a Monday changes clothes a handful of times, not every check", changes >= 4 && changes <= 6, changes + " changes");
    /* holding: same outfit across a stretch */
    NOW = new Date(2026, 11, 9, 9, 0).getTime(); const a = w.currentOutfit(ch).desc;
    NOW = new Date(2026, 11, 9, 16, 45).getTime(); const b = w.currentOutfit(ch).desc;
    check("work outfit held all workday", a === b, a);
    NOW = new Date(2026, 11, 9, 23, 30).getTime(); const s1 = w.currentOutfit(ch).desc;
    NOW = new Date(2026, 11, 10, 6, 45).getTime(); const s2 = w.currentOutfit(ch).desc;
    check("same sleepwear from bedtime into the morning", s1 === s2, s1);
    NOW = new Date(2026, 11, 10, 9, 0).getTime(); const wk = w.currentOutfit(ch);
    check("work outfit is a work item", wk.occ === "work" && /blazer|sweater dress/.test(wk.desc), wk.desc);
    NOW = new Date(2026, 11, 11, 20, 0).getTime(); const fri = w.currentOutfit(ch);
    check("Friday night picks a going-out outfit", /slip dress|sequin/.test(fri.desc), fri.desc);
    /* 3. pictures */
    NOW = new Date(2026, 11, 14, 10, 0).getTime();     // Monday work
    const workDesc = w.currentOutfit(ch).desc;
    const d1 = w.dressPhoto(ch, "smiling at her desk, sunlight through the window", true, false);
    check("a selfie is dressed in what they have on", d1.indexOf(workDesc) > 0 && /not the clothes from the references/.test(d1), d1);
    const d0 = w.dressPhoto(ch, "a latte on the desk", false, false);
    check("a photo of something else is left alone", d0 === "a latte on the desk");
    const d2 = w.dressPhoto(ch, "standing in the office bathroom mirror wearing a red wrap dress and black heels, grinning", true, false);
    check("a described outfit stands", !/Wearing:/.test(d2) && /red wrap dress/.test(d2));
    check("and becomes what they have on", ch.outfit.manual && /red wrap dress and black heels/.test(ch.outfit.desc) && !/grinning/.test(ch.outfit.desc), JSON.stringify(ch.outfit.desc));
    NOW = new Date(2026, 11, 14, 14, 0).getTime();
    check("the changed outfit holds through the workday", /red wrap dress/.test(w.dressPhoto(ch, "at lunch, laughing", true, false)));
    check("the prompt line says so too", /red wrap dress/.test(w.wearingBlock(ch)));
    NOW = new Date(2026, 11, 14, 17, 30).getTime();
    check("until it's time to change (gym)", !/red wrap dress/.test(w.currentOutfit(ch).desc) && w.currentOutfit(ch).occ === "active", w.currentOutfit(ch).desc);
    const nude = w.dressPhoto(ch, "fully naked in the shower", true, false);
    check("a nude description is never dressed", nude === "fully naked in the shower");
    const fr = w.dressPhoto(ch, "her water bottle on the gym floor", false, true);
    check("a front-camera shot only mentions clothes if they show", /if any of their clothes show at all/.test(fr));
    w.storyNow = () => NOW;
    /* 4. the whole prompt carries it */
    const convo = w.S.convos ? null : null;
    let sp = ""; try { sp = w.sysPrompt(ch, null); } catch (e) { sp = "ERR " + e.message; }
    check("system prompt includes what they're wearing", /What you're wearing right now:/.test(sp), sp.slice(0, 80));
    /* 5. turned off */
    ch.wardOn = false;
    check("turned off: no outfit, pictures untouched", w.currentOutfit(ch) === null && w.dressPhoto(ch, "smiling", true, false) === "smiling");
    ch.wardOn = true;
    /* 6. the form */
    w.openCharForm(ch.id);
    const rows = w.document.querySelectorAll("#wd-rows .lrow").length;
    check("form shows the wardrobe grouped", rows === 8, rows + " group rows");
    w.document.querySelector("#wd-rows .lrow").click();
    check("tapping a group opens it", w.document.querySelectorAll("#wd-rows .lrow.wd").length >= 1);
    w.document.getElementById("nc-fashion").value = "soft knits and denim, gold jewellery";
    w.editWard.splice(1, 1);
    w.saveChar();
    check("saving keeps style and the edited wardrobe", ch.fashion === "soft knits and denim, gold jewellery" && ch.wardrobe.length === items.length - 1);
    w.openCharForm(ch.id); w.editWard = []; w.renderWardRows();
    await new Promise(r => { w.document.getElementById("wd-ai").click(); setTimeout(r, 80); });
    check("Write with AI fills the list", w.editWard.length === lines.length && /from their pictures|Sleepwear/.test(w.document.getElementById("wd-rows").textContent));
    w.openProfile(ch.id);
    check("profile shows style and what they're wearing", /Wearing now/.test(w.document.getElementById("pf-about").textContent) && /Style/.test(w.document.getElementById("pf-about").textContent));
    /* 6b. a reply that drops or swaps a column, and wardrobes saved with tags for clothes */
    const okLines = lines.slice();
    lines.length = 0;
    lines.push("sleep | sage silk cami and matching shorts set | bed, summer",
      "sleep | sleeping, summer", "sleep | mid | sleeping, winter",
      "casual | white tee tucked into straight-leg jeans, gold hoops, loafers | errands | light");
    okLines.slice(1).forEach(l => lines.push(l));
    const odd = await new Promise((res, rej) => w.writeWardrobe(Object.assign({}, ch), [], (e, it) => e ? rej(e) : res(it)));
    const cami = odd.find(x => /silk cami/.test(x.desc)), tee = odd.find(x => /straight-leg/.test(x.desc));
    check("a line missing its warmth still gives the outfit", cami && cami.tags.join() === "bed,summer", JSON.stringify(cami));
    check("a line with the warmth last still parses", tee && tee.warm === "light" && tee.tags.join() === "errands", JSON.stringify(tee));
    check("lines with only situations are dropped", !odd.some(x => /^sleeping,/.test(x.desc)), odd.map(x => x.desc).slice(0, 4).join(" / "));
    check("tags alone count as broken, outfits don't", w.outfitBroken("sleeping, summer") && w.outfitBroken("home, relaxing") &&
      !w.outfitBroken("grey sweatpants") && !w.outfitBroken("sage silk cami and matching shorts set") &&
      ["date, drinks", "beach, swim", "interview, conference", "yoga, studio", "office, meeting", "club, drinks, bar", "festival, summer"].every(x => w.outfitBroken(x)));
    lines.length = 0; okLines.forEach(l => lines.push(l));
    const good = items.slice(0, 6), junk = ["sleeping, summer", "sleeping, winter", "home, relaxing", "office, meeting"]
      .map((d, i) => ({id: "bad" + i, occ: [i < 2 ? "sleep" : i < 3 ? "lounge" : "work"], warm: "mid", desc: d, tags: []}));
    ch.wardrobe = good.concat(junk); ch.outfit = {id: "bad0", desc: "sleeping, summer", occ: "sleep", at: NOW, day: w.outfitDay(ch, NOW)};
    NOW = new Date(2026, 11, 7, 6, 30).getTime();
    check("a broken outfit is never worn", !w.outfitBroken(w.currentOutfit(ch).desc), w.currentOutfit(ch).desc);
    w.openCharForm(ch.id); w.wdOpen.sleep = true; w.renderWardRows();
    const rowsTxt = w.document.getElementById("wd-rows").textContent;
    check("the editor flags outfits saved without clothes", /saved without the clothes/.test(rowsTxt) && /Clothes missing/.test(rowsTxt), rowsTxt.slice(0, 200));
    check("groups say when they're worn", /Bed, and first thing/.test(rowsTxt) && /Relaxing at home/.test(rowsTxt) && !/EXPAND|expand_/.test(rowsTxt));
    const realImages = w.imagesReady, realRefs = w.charRefs;
    w.imagesReady = () => true; w.charRefs = () => ["data:image/png;base64,AAA"]; w.WARDFAIL[ch.id] = 0;
    await new Promise(r => { w.ensureWardrobe(ch); setTimeout(r, 120); });
    check("a broken wardrobe is rewritten, keeping the good outfits", w.wardBroken(ch) === 0 &&
      good.every(g => ch.wardrobe.some(x => x.id === g.id)) && ch.wardrobe.filter(x => x.ref).length === 1, ch.wardrobe.length + " outfits");
    check("the open editor shows the rewritten wardrobe", w.wardBroken({wardrobe: w.editWard}) === 0 && !/Clothes missing/.test(w.document.getElementById("wd-rows").textContent));
    w.imagesReady = realImages; w.charRefs = realRefs;
    /* 7. a new character from the form */
    w.openCharForm(null);
    w.document.getElementById("nc-name").value = "Test Person";
    w.document.getElementById("nc-fashion").value = "all black";
    w.editWard = [{id: "wx", occ: ["casual"], warm: "mid", desc: "black jeans, black tee", tags: []}];
    w.saveChar();
    const np = w.S.chars[w.S.chars.length - 1];
    check("a new character keeps style and wardrobe", np.fashion === "all black" && np.wardrobe.length === 1 && np.wardOn === true);
    check("no page errors during the run", !errors.length, errors.join(" | "));
  } catch (e) { check("harness ran", false, e.stack); }
  let bad = 0;
  res.forEach(r => { if (!r.ok) bad++; console.log((r.ok ? "PASS " : "FAIL ") + r.n + (r.ok ? "" : "  — " + r.d)); });
  console.log(bad ? bad + " failed" : "all " + res.length + " passed");
  process.exit(bad ? 1 : 0);
}, 1500);
