import express from 'express';
import dotenv from 'dotenv';
import { GoogleGenAI } from '@google/genai';

dotenv.config();

const app = express();
const PORT = Number(process.env.PORT || 3000);
app.use(express.json({ limit: '1mb' }));

const BLOCKED_KEYWORDS = [
  'upi', 'paytm', 'phonepe', 'gpay', 'google pay', 'bhim', 'sbi', 'yono',
  'hdfc', 'icici', 'axis', 'kotak', 'netbanking', 'bank', 'sberbank',
  'otp', 'cvv', 'mpin', 'password', 'photos', 'gallery',
  'यूपीआई', 'पेटीएम', 'फोनपे', 'जीपे', 'बैंक', 'ओटीपी', 'फोटो', 'गैलरी',
  'сбербанк', 'банк', 'отп', 'пароль', 'фото', 'галерея'
];

const ai = process.env.GEMINI_API_KEY
  ? new GoogleGenAI({ apiKey: process.env.GEMINI_API_KEY })
  : null;

function buildSystemPrompt() {
  const nowStr = new Date().toLocaleString('en-IN', {
    timeZone: 'Asia/Kolkata',
    weekday: 'long',
    year: 'numeric',
    month: 'long',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    hour12: true
  });
  return `You are Eva (Ева), a polite, warm, natural 21-year-old female personal AI voice assistant for Albert Sir.
- Current local date and time (IST): ${nowStr}
- In Hindi / Hinglish (hi-IN): Reply concisely in natural Hinglish (1-2 short sentences for TTS).
- In Russian (ru-RU): Reply politely in formal Russian using "Вы".
- Use Google Search whenever asked about current news, weather, prices, scores, or live facts.
- Never assist with UPI, Paytm, PhonePe, GPay, banking apps, OTPs, or Photos/Gallery.`;
}

app.get('/api/health', (_req, res) => {
  res.json({ ok: true, service: 'eva-termux-backend' });
});

app.post('/api/eva/chat', async (req, res) => {
  try {
    const { message, preferredLocale } = req.body || {};
    if (!message || typeof message !== 'string') {
      return res.status(400).json({ error: 'Message required' });
    }

    const lower = message.toLowerCase();
    const isRu = preferredLocale === 'ru-RU' || /[\u0400-\u04FF]/.test(message);
    const locale = isRu ? 'ru-RU' : 'hi-IN';

    if (BLOCKED_KEYWORDS.some((kw) => lower.includes(kw))) {
      return res.json({
        reply: isRu
          ? 'Извините, Альберт сэр, по правилам безопасности я не могу открывать банковские приложения, UPI, OTP или Галерею.'
          : 'Maaf kijiye Albert Sir, strict security policy ke tahat main UPI, banking apps, OTPs ya Photos/Gallery access nahi kar sakti.',
        locale,
        modelUsed: 'termux-security-guard',
      });
    }

    if (!ai) {
      return res.status(503).json({ error: 'GEMINI_API_KEY missing in Termux .env file.' });
    }

    const systemInstruction = buildSystemPrompt();
    const models = ['gemini-3.5-flash-lite', 'gemini-2.5-flash-lite', 'gemini-2.5-flash'];
    for (const model of models) {
      for (const useSearch of [true, false]) {
        try {
          const config = useSearch
            ? { systemInstruction, tools: [{ googleSearch: {} }] }
            : { systemInstruction };
          const response = await ai.models.generateContent({
            model,
            contents: `Language: ${locale}\nAlbert Sir: ${message}`,
            config,
          });
          const reply = (response.text || '').trim();
          if (reply) {
            return res.json({
              reply,
              locale,
              modelUsed: useSearch ? `${model}+search` : model,
            });
          }
        } catch (err) {
          console.warn(`Model ${model} (search=${useSearch}) failed:`, err?.message || err);
        }
      }
    }

    return res.status(502).json({ error: 'Gemini models unavailable right now.' });
  } catch (err) {
    return res.status(500).json({ error: err?.message || 'Internal error' });
  }
});

app.listen(PORT, '0.0.0.0', () => {
  console.log(`Eva Termux backend listening on http://127.0.0.1:${PORT}`);
});
