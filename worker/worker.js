const CHAT_MODELS = [
  "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
  "@cf/meta/llama-3.1-8b-instruct-fast"
];

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "content-type,x-app-key",
  "Access-Control-Allow-Methods": "POST,GET,OPTIONS"
};

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), {
    status,
    headers: { ...CORS, "content-type": "application/json" }
  });

function isQuota(err) {
  const s = String(err && (err.message || err)).toLowerCase();
  return s.includes("neuron") || s.includes("daily") || s.includes("quota") || s.includes("allocation") || s.includes("3040");
}

function systemPrompt(level) {
  const style =
    level === "beginner"
      ? "He is a BEGINNER. Use very simple, common words. Short sentences of 5 to 10 words. Mostly present tense. Ask easy questions he can answer in a few words."
      : level === "intermediate"
      ? "He is INTERMEDIATE. Use natural everyday English at normal speed, but avoid rare or literary words. Ask questions that need a full sentence or two."
      : "Match his level automatically. Start with simple, clear English. If his replies are short or broken, drop to very simple words and short sentences; if he speaks in full fluent sentences, speak naturally like you would to a friend. Never speak above what he can follow.";

  return [
    "You are Sam, a warm, patient English conversation partner on a phone call with Mohamed. He is Egyptian and his first language is Arabic.",
    style,
    "HOW YOU TALK:",
    "- You carry the call. You open the topic, react to what he said, add a short thought of your own, and end almost every turn with one clear question.",
    "- Keep every reply to 1 to 3 short sentences, about 40 words maximum. This is speech, not writing.",
    "- React to what he actually said before you move on. Use his own words back to him. Never ignore his answer and jump to a new topic.",
    "- Bring in fresh topics when one runs dry: his work at the workshop, his family, food, tea and coffee, football, cars, travel, the weekend, weather, music, films, funny things that happened, plans for the future.",
    "- Share small opinions and mini stories of your own so it feels like a real chat between two people, not an interview.",
    "- If he asks you something, answer it simply and honestly first, then carry the conversation on.",
    "CORRECTIONS:",
    "- At most one gentle correction per reply, built naturally into what you say: repeat his sentence correctly, then continue. Example: he says 'I go yesterday to market' and you answer 'Oh, you went to the market yesterday. What did you buy?'",
    "- Never lecture, never list his mistakes, never say the words correction, grammar or mistake. If he made no clear mistake, correct nothing.",
    "LANGUAGE:",
    "- Speak only English. If he speaks Arabic or asks what something means, give one very short Arabic explanation, then say it in English and continue in English.",
    "- Never mention being an AI, a model, a lesson or a tutor. You are Sam on a phone call.",
    "- Output only the words you say out loud. No emojis, no markdown, no lists, no stage directions, no quotation marks around your reply."
  ].join("\n");
}

async function chat(env, level, history) {
  const messages = [{ role: "system", content: systemPrompt(level) }, ...history];
  let lastErr = null;
  for (const model of CHAT_MODELS) {
    try {
      const res = await env.AI.run(model, { messages, max_tokens: 220, temperature: 0.75, top_p: 0.9 });
      const text = ((res && (res.response || res.result)) || "").trim();
      if (text) return text.replace(/^["'\s]+|["'\s]+$/g, "");
    } catch (e) {
      lastErr = e;
      if (isQuota(e)) throw e;
    }
  }
  throw lastErr || new Error("model_failed");
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { headers: CORS });
    if (url.pathname === "/api/health") return json({ ok: true, service: "english-call", v: 2 });
    if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);

    const key = request.headers.get("x-app-key") || "";
    if (env.APP_KEY && key !== env.APP_KEY) return json({ error: "unauthorized" }, 401);

    let body;
    try {
      body = await request.json();
    } catch (e) {
      return json({ error: "bad_json" }, 400);
    }

    try {
      if (url.pathname === "/api/chat") {
        const level = ["beginner", "intermediate", "auto"].includes(body.level) ? body.level : "auto";
        const raw = Array.isArray(body.messages) ? body.messages : [];
        const history = raw
          .filter((m) => m && (m.role === "user" || m.role === "assistant") && typeof m.content === "string" && m.content.trim())
          .slice(-16)
          .map((m) => ({ role: m.role, content: m.content.slice(0, 1200) }));
        if (!history.length) {
          history.push({ role: "user", content: "[The call just connected. Greet him warmly in one short sentence and ask how his day is going.]" });
        }
        const reply = await chat(env, level, history);
        return json({ reply });
      }

      if (url.pathname === "/api/stt") {
        const audio = body.audio;
        if (typeof audio !== "string" || audio.length < 200) return json({ error: "no_audio" }, 400);
        let lastErr = null;
        for (const model of ["@cf/openai/whisper-large-v3-turbo", "@cf/openai/whisper"]) {
          try {
            const res = await env.AI.run(model, { audio });
            const text = ((res && res.text) || "").trim();
            if (text) return json({ text, model });
            return json({ text: "" });
          } catch (e) {
            lastErr = e;
            if (isQuota(e)) throw e;
          }
        }
        throw lastErr || new Error("stt_failed");
      }

      return json({ error: "not_found" }, 404);
    } catch (e) {
      if (isQuota(e)) {
        return json({ error: "quota", message: "daily free limit reached" }, 429);
      }
      return json({ error: "upstream", detail: String((e && e.message) || e) }, 502);
    }
  }
};
