/**
 * Optional BYOK Multimodal Vision & UX Triage Judge.
 *
 * Activates automatically in CI when ANY supported LLM credential secret is set:
 *   - OPENAI_API_KEY (+ optional OPENAI_BASE_URL / LLM_MODEL)
 *   - OPENROUTER_API_KEY
 *   - ANTHROPIC_API_KEY
 *   - GEMINI_API_KEY
 *
 * When no external LLM key is present in GitHub Secrets, reports an explicit
 * `status: "skipped_missing_credential"` record (never silently pretends to have run,
 * and never falls back to local execution). Deterministic accessibility-tree, layout,
 * dark-mode, RTL, network, and cross-surface parity agents ALWAYS run regardless.
 */

import fs from "node:fs";

export function detectConfiguredLlmProvider(env = process.env) {
  if (env.OPENAI_API_KEY) {
    return {
      provider: "openai",
      apiKey: env.OPENAI_API_KEY,
      baseUrl: (env.OPENAI_BASE_URL || "https://api.openai.com/v1").replace(/\/$/, ""),
      model: env.LLM_MODEL || "gpt-4o-mini",
    };
  }
  if (env.OPENROUTER_API_KEY) {
    return {
      provider: "openrouter",
      apiKey: env.OPENROUTER_API_KEY,
      baseUrl: "https://openrouter.ai/api/v1",
      model: env.LLM_MODEL || "openai/gpt-4o-mini",
    };
  }
  if (env.GEMINI_API_KEY) {
    return {
      provider: "gemini",
      apiKey: env.GEMINI_API_KEY,
      model: env.LLM_MODEL || "gemini-2.5-flash",
    };
  }
  if (env.ANTHROPIC_API_KEY) {
    return {
      provider: "anthropic",
      apiKey: env.ANTHROPIC_API_KEY,
      model: env.LLM_MODEL || "claude-sonnet-4-20250514",
    };
  }
  return null;
}

const SYSTEM_PROMPT = `You are a strict end-user QA judge reviewing screenshots and journey logs from Universal Android Flasher (WebUSB PWA + Android Phone-to-Phone OTG app).
Identify ONLY real, concrete, high-confidence UX or visual defects visible in the screenshots or logs (e.g., overlapping/clipped text, unreadable contrast, confusing dead ends, broken dark mode, broken RTL mirroring, misleading buttons).
Do NOT hallucinate issues or flag expected cloud-runner limitations (like no physical USB cable attached or Firefox lacking WebUSB when a clear fallback banner is displayed).
Return ONLY valid JSON: {"findings": [{"severity": "high|medium|low", "confidence": "high|medium|low", "title": "...", "userImpact": "...", "surface": "web|android", "screenshot": "..."}]}`;

export async function runOptionalLlmVisionJudge({ summaryMarkdown, screenshotPaths = [] }) {
  const cfg = detectConfiguredLlmProvider();
  if (!cfg) {
    return {
      status: "skipped_missing_credential",
      provider: null,
      model: null,
      reason:
        "No LLM API key secret configured in GitHub Actions (supported: OPENAI_API_KEY, GEMINI_API_KEY, ANTHROPIC_API_KEY, OPENROUTER_API_KEY). Deterministic + accessibility-tree persona agents & cross-surface parity judge still executed in full.",
      findings: [],
    };
  }

  // Pick up to 4 representative screenshots (< 600 KB each) to keep token cost bounded.
  const images = [];
  for (const p of screenshotPaths) {
    if (images.length >= 4) break;
    if (!p || !fs.existsSync(p)) continue;
    const buf = fs.readFileSync(p);
    if (buf.length > 0 && buf.length <= 900_000) {
      images.push({ path: p, b64: buf.toString("base64") });
    }
  }

  const promptText = `Review this cloud end-user agent QA summary and the attached screenshots. Return JSON findings only.\n\n${summaryMarkdown.slice(0, 6000)}`;

  try {
    let rawText = "";
    if (cfg.provider === "openai" || cfg.provider === "openrouter") {
      const content = [
        { type: "text", text: promptText },
        ...images.map((im) => ({
          type: "image_url",
          image_url: { url: `data:image/png;base64,${im.b64}`, detail: "low" },
        })),
      ];
      const res = await fetch(`${cfg.baseUrl}/chat/completions`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${cfg.apiKey}`,
        },
        body: JSON.stringify({
          model: cfg.model,
          temperature: 0.1,
          response_format: { type: "json_object" },
          messages: [
            { role: "system", content: SYSTEM_PROMPT },
            { role: "user", content },
          ],
        }),
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}: ${(await res.text()).slice(0, 240)}`);
      const data = await res.json();
      rawText = data?.choices?.[0]?.message?.content || "{}";
    } else if (cfg.provider === "gemini") {
      const parts = [
        { text: `${SYSTEM_PROMPT}\n\n${promptText}` },
        ...images.map((im) => ({ inline_data: { mime_type: "image/png", data: im.b64 } })),
      ];
      const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(cfg.model)}:generateContent?key=${encodeURIComponent(cfg.apiKey)}`;
      const res = await fetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          contents: [{ parts }],
          generationConfig: { temperature: 0.1, responseMimeType: "application/json" },
        }),
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}: ${(await res.text()).slice(0, 240)}`);
      const data = await res.json();
      rawText = data?.candidates?.[0]?.content?.parts?.[0]?.text || "{}";
    } else if (cfg.provider === "anthropic") {
      const content = [
        ...images.map((im) => ({
          type: "image",
          source: { type: "base64", media_type: "image/png", data: im.b64 },
        })),
        { type: "text", text: promptText },
      ];
      const res = await fetch("https://api.anthropic.com/v1/messages", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-api-key": cfg.apiKey,
          "anthropic-version": "2023-06-01",
        },
        body: JSON.stringify({
          model: cfg.model,
          max_tokens: 1500,
          system: SYSTEM_PROMPT,
          messages: [{ role: "user", content }],
        }),
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}: ${(await res.text()).slice(0, 240)}`);
      const data = await res.json();
      rawText = data?.content?.find((c) => c.type === "text")?.text || "{}";
    }

    const match = rawText.match(/\{[\s\S]*\}/);
    const parsed = JSON.parse(match ? match[0] : rawText);
    return {
      status: "completed",
      provider: cfg.provider,
      model: cfg.model,
      screenshotsReviewed: images.map((i) => i.path),
      findings: Array.isArray(parsed.findings) ? parsed.findings : [],
    };
  } catch (err) {
    return {
      status: "error",
      provider: cfg.provider,
      model: cfg.model,
      reason: err instanceof Error ? err.message : String(err),
      findings: [],
    };
  }
}
