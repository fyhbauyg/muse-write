
import sys, json, re, os
PSY = ["他想","她想","心里","心想","暗自","感到","觉得","明白过来","暗想","心里想","不由"]
LEX = {
  "gudian": ["老爷","公子","少爷","小姐","府上","丫鬟","袖","袍","衫","榻","书院","轿","酒肆","时分","罢了","便是","岂"],
  "xuanyi": ["忽然","似乎","阴影","影子","血","夜","门缝","脚步","安静","不对劲","盯着","冷","湿","味道","响"],
  "yishi": ["——","……","记忆","恍惚","碎片","仿佛","感觉","好像","一瞬间","忽然想起"],
  "wangwen": ["系统","面板","宿主","打脸","逆袭","技能","等级","任务","奖励","签到"],
  "lenglie": ["刀","骨","沉默","没有","不动","慢慢","血","冷","一声不吭"],
  "baimiao": ["手","脚","头","眼睛","门","窗","墙","桌","椅","鞋","衣","走","站","坐","拿","放"]
}
def load(p):
    if p.lower().endswith(".docx"):
        from docx import Document
        return "\n".join(x.text.strip() for x in Document(p).paragraphs if x.text.strip())
    return open(p, encoding="utf-8", errors="ignore").read()
def metrics(txt):
    body = txt.replace("\n", "")
    sents = [s for s in re.split(r"[。！？…]+", body) if s.strip()]
    lens = [len(s) for s in sents] or [0]
    lines = [l for l in txt.split("\n") if l.strip()]
    dial = sum(1 for l in lines if l.lstrip().startswith("“") or l.lstrip().startswith('"'))
    n = max(1, len(body))
    return {
        "chars": len(body), "sentences": len(sents),
        "avg_sent": round(sum(lens)/len(lens), 2),
        "p90_sent": sorted(lens)[int(len(lens)*0.9)-1] if lens else 0,
        "short_ratio": round(sum(1 for x in lens if x <= 12)/len(lens), 3),
        "dialogue_ratio": round(dial/max(1,len(lines)), 3),
        "psych_density": round(sum(body.count(k) for k in PSY)*1000/n, 2),
        "first_person_density": round(body.count("我")*1000/n, 2),
        "third_person_density": round((body.count("他")+body.count("她"))*1000/n, 2),
        "second_person_density": round(body.count("你")*1000/n, 2),
        "quote_density": round((body.count("“")+body.count("”"))*1000/n, 2),
        "ellipsis_density": round((body.count("…")+body.count("——"))*1000/n, 2)
    }
def style_scores(txt):
    n = max(1, len(txt))
    out = {}
    for k, words in LEX.items():
        c = sum(txt.count(w) for w in words)
        out[k] = round(c*1000/n, 2)
    return out
def guess_person(m):
    f, t, s = m["first_person_density"], m["third_person_density"], m["second_person_density"]
    if t >= f*1.2 and t >= s: return "third"
    if f > t: return "first"
    return "second"
def dist(m, tgt):
    def rng(key):
        lo, hi = tgt[key]; v = m[key]
        if lo <= v <= hi: return 0.0
        return min(abs(v-lo), abs(v-hi))/max(1e-6, (hi-lo) or 1)
    return rng("avg_sent")*2 + rng("short_ratio")*1.5 + rng("dialogue_ratio")*1.5 + rng("psych_density")*1.5
def main():
    if len(sys.argv) < 2: print("usage: fingerprint.py <file...> [--json out]"); return
    args=[a for a in sys.argv[1:] if not a.startswith("--")]
    out_json=None
    if "--json" in sys.argv:
        out_json=sys.argv[sys.argv.index("--json")+1]; args=[a for a in args if a!=out_json]
    root=os.environ.get("MW_ROOT",".")
    dims=json.load(open(os.path.join(root,"spec/prompt/dimensions.v2.json"),encoding="utf-8"))
    files=[]; joined=[]
    for p in args:
        txt=load(p); files.append({"file":os.path.basename(p),"metrics":metrics(txt)}); joined.append(txt)
    agg={k: round(sum(f["metrics"][k] for f in files)/len(files),2) for k in files[0]["metrics"]}
    person=guess_person(agg); ss=style_scores("\n".join(joined))
    ranked=[]
    for prof in dims["profiles"]:
        d=dist(agg,prof["targets"])
        if person=="third" and not prof["person"].startswith("third"): d+=2.5
        if person=="first" and prof["person"]!="first": d+=2.5
        if person=="second" and prof["person"]!="second": d+=2.0
        lex=ss.get(prof["style"],0.0)
        ranked.append({"profile":prof["id"],"label":prof["label"],"distance":round(d,3),"style_score":lex,"final":round(d - lex*0.02,3),"order":len(ranked)})
    ranked.sort(key=lambda x:(x["final"], x["distance"], x["order"]))
    res={"files":files,"aggregate":agg,"person_guess":person,"style_scores":ss,
         "recommend":ranked[:5]}
    if out_json: open(out_json,"w",encoding="utf-8").write(json.dumps(res,ensure_ascii=False,indent=1))
    print(json.dumps(res["recommend"][:3],ensure_ascii=False))
if __name__=="__main__": main()
