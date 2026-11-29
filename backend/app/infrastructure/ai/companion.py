from __future__ import annotations

import json
import logging
import re
from dataclasses import dataclass, field
from typing import Any

import httpx

from app.core.config import get_settings
from app.infrastructure.ai.base import LLMToolCall

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class CompanionTurnDecision:
    """Structured AI caretaker response, grievance assessment, and escalation decision."""

    reply_text: str
    intent: str
    detected_language: str = "en-IN"
    severity: str = "normal"  # "normal" | "moderate_grievance" | "serious_matter" | "critical_emergency"
    is_emergency: bool = False
    urgency_level: str = "normal"  # "normal" | "urgent" | "critical"
    detected_symptoms: list[str] = field(default_factory=list)
    grievance_summary: str | None = None
    transfer_reason: str | None = None
    request_family_callback: bool = False
    reminder_request: dict[str, Any] | None = None
    completed_reminder_ids: list[str] = field(default_factory=list)
    completed_routine_ids: list[str] = field(default_factory=list)
    should_end_call: bool = False
    tool_calls: list[LLMToolCall] = field(default_factory=list)


_EMERGENCY_PATTERNS: list[tuple[str, re.Pattern[str], str]] = [
    (
        "chest_pain",
        re.compile(
            r"\b(chest pain|heart attack|heart pain|seene me dard|seene mein dard|chhati me dard)\b|"
            r"(सीने में दर्द|दिल का दौरा|छाती में दर्द)",
            re.IGNORECASE,
        ),
        "critical",
    ),
    (
        "breathing_difficulty",
        re.compile(
            r"\b(can'?t breathe|cannot breathe|short of breath|shortness of breath|breathing trouble|"
            r"saans nahi|saans phool)\b|(सांस लेने में दिक्कत|सांस फूल)",
            re.IGNORECASE,
        ),
        "critical",
    ),
    (
        "fall_or_injury",
        re.compile(
            r"\b(i fell|fell down|fallen|slipped|fracture|broken bone|gir gaya|gir gayi)\b|"
            r"(गिर गया|गिर गई|चोट लगी)",
            re.IGNORECASE,
        ),
        "critical",
    ),
    (
        "fainting_or_dizziness",
        re.compile(
            r"\b(fainting|fainted|unconscious|blackout|dizzy|vertigo|chakkar|behosh)\b|"
            r"(चक्कर|बेहोश)",
            re.IGNORECASE,
        ),
        "urgent",
    ),
    (
        "bleeding_or_acute_trauma",
        re.compile(
            r"\b(bleeding|heavy blood|burn|fire|accident|stroke|paralysis|numbness|"
            r"khoon|jal gaya)\b|(खून)",
            re.IGNORECASE,
        ),
        "critical",
    ),
    (
        "explicit_emergency",
        re.compile(
            r"\b(emergency|help me|urgent help|call ambulance|ambulance|sos|save me|"
            r"bachao|madad karo|mujhe madad|tabiyat bahut kharab)\b|(बचाओ|मदद)",
            re.IGNORECASE,
        ),
        "critical",
    ),
]

_SERIOUS_GRIEVANCE_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    (
        "neglect_or_abuse",
        re.compile(
            r"\b(abuse|mistreat|mistreated|hit me|hitting|slapped|beaten|locked me|"
            r"no food|starving|haven'?t eaten for days|stopped my medicine|took my money|"
            r"khana nahi diya|dawai nahi di|maara|peeta|band kar diya|pareshan karte)\b|"
            r"(खाना नहीं दिया|दवाई नहीं दी|मारा|परेशान करते)",
            re.IGNORECASE,
        ),
    ),
    (
        "severe_distress_or_safety",
        re.compile(
            r"\b(want to die|don'?t want to live|kill myself|suicide|unsafe|scared at home|"
            r"lost outside|can'?t find my home|severe pain|unbearable pain|"
            r"bahut zyada dard|bardasht nahi|marna chahta|marna chahti|rasta bhool|ghar nahi mil)\b|"
            r"(बहुत ज्यादा दर्द|मरना चाहता|मरना चाहती|रास्ता भूल)",
            re.IGNORECASE,
        ),
    ),
    (
        "serious_unresolved_grievance",
        re.compile(
            r"\b(serious matter|serious issue|urgent complaint|talk to caretaker|"
            r"connect caretaker|complain about|no one is helping me)\b|"
            r"(गंभीर बात|शिकायत)",
            re.IGNORECASE,
        ),
    ),
]

_MODERATE_GRIEVANCE_PATTERNS: re.Pattern[str] = re.compile(
    r"\b(lonely|alone|sad|cry|crying|ignored|nobody talks|nobody cares|rude|argued|fight|"
    r"upset|worried|anxious|stressed|hurt feelings|miss my|no one called|"
    r"akela|akeli|udaas|ro raha|ro rahi|bura laga|baat nahi karte|ignore|"
    r"gussa|chinta|pareshani|man nahi lag)\b|"
    r"(अकेला|अकेली|उदास|बुरा लगा|बात नहीं करते|परेशानी)",
    re.IGNORECASE,
)


def detect_emergency_signals(utterance: str) -> tuple[bool, list[str], str]:
    """Deterministic safety-net classifier for medical and safety emergencies."""
    symptoms: list[str] = []
    urgency = "normal"
    for label, pattern, level in _EMERGENCY_PATTERNS:
        if pattern.search(utterance):
            symptoms.append(label)
            if level == "critical":
                urgency = "critical"
            elif urgency == "normal":
                urgency = "urgent"
    return bool(symptoms), symptoms, urgency


def detect_serious_grievance(utterance: str) -> tuple[bool, list[str]]:
    """Detect serious grievances (neglect, abuse, severe pain/distress, safety risk)."""
    flags: list[str] = []
    for label, pattern in _SERIOUS_GRIEVANCE_PATTERNS:
        if pattern.search(utterance):
            flags.append(label)
    return bool(flags), flags


def detect_language_and_style(utterance: str, default_language: str) -> tuple[str, str]:
    """Infer spoken language BCP-47 tag and reply style ('devanagari' | 'hinglish' | 'english')."""
    if any("\u0900" <= ch <= "\u097f" for ch in utterance):
        if default_language.lower().startswith("mr"):
            return "mr-IN", "devanagari"
        return "hi-IN", "devanagari"
    if any("\u0b80" <= ch <= "\u0bff" for ch in utterance):
        return "ta-IN", "english"
    if any("\u0980" <= ch <= "\u09ff" for ch in utterance):
        return "bn-IN", "english"

    hinglish_words = {
        "mujhe",
        "mera",
        "meri",
        "mere",
        "aap",
        "hum",
        "main",
        "hai",
        "hain",
        "nahi",
        "dard",
        "dawai",
        "madad",
        "chakkar",
        "namaste",
        "kaise",
        "kya",
        "kyu",
        "bahut",
        "khana",
        "paani",
        "akela",
        "udaas",
        "beta",
        "beti",
        "ghar",
        "tabiyat",
        "bura",
        "koi",
    }
    tokens = set(re.findall(r"[a-zA-Z]+", utterance.lower()))
    if tokens & hinglish_words:
        return "hi-IN", "hinglish"
    if default_language.lower().startswith("hi") and len(tokens) <= 2:
        return "hi-IN", "hinglish"
    return "en-IN", "english"


def _extract_json_object(raw_text: str) -> dict[str, Any] | None:
    cleaned = raw_text.strip()
    if cleaned.startswith("```"):
        cleaned = re.sub(r"^```(?:json)?\s*|\s*```$", "", cleaned, flags=re.DOTALL).strip()
    try:
        parsed = json.loads(cleaned)
        return parsed if isinstance(parsed, dict) else None
    except json.JSONDecodeError:
        match = re.search(r"\{.*\}", cleaned, flags=re.DOTALL)
        if not match:
            return None
        try:
            parsed = json.loads(match.group(0))
            return parsed if isinstance(parsed, dict) else None
        except json.JSONDecodeError:
            return None


class SaathiCompanionAgent:
    """Empathetic caretaker AI agent with language matching and grievance/emergency escalation."""

    async def respond(
        self,
        *,
        system_prompt: str,
        history: list[dict[str, str]],
        user_utterance: str,
        language: str,
        elder_context: dict[str, Any],
    ) -> CompanionTurnDecision:
        detected_lang, style = detect_language_and_style(user_utterance, language)
        safety_emergency, safety_symptoms, safety_urgency = detect_emergency_signals(user_utterance)
        serious_grievance, grievance_flags = detect_serious_grievance(user_utterance)

        settings = get_settings()
        llm_decision: CompanionTurnDecision | None = None
        if settings.gemini_api_key:
            llm_decision = await self._call_gemini(
                api_key=settings.gemini_api_key,
                model=settings.gemini_model,
                system_prompt=system_prompt,
                history=history,
                user_utterance=user_utterance,
                detected_lang=detected_lang,
                elder_context=elder_context,
            )
        elif settings.openai_api_key:
            llm_decision = await self._call_openai(
                api_key=settings.openai_api_key,
                model=settings.openai_model,
                system_prompt=system_prompt,
                history=history,
                user_utterance=user_utterance,
                detected_lang=detected_lang,
                elder_context=elder_context,
            )

        if llm_decision is None:
            return self._local_caretaker_response(
                history=history,
                user_utterance=user_utterance,
                detected_lang=detected_lang,
                style=style,
                elder_context=elder_context,
                safety_emergency=safety_emergency,
                safety_symptoms=safety_symptoms,
                safety_urgency=safety_urgency,
                serious_grievance=serious_grievance,
                grievance_flags=grievance_flags,
            )

        escalate_required = llm_decision.is_emergency or safety_emergency or serious_grievance
        merged_symptoms = list(
            dict.fromkeys([*llm_decision.detected_symptoms, *safety_symptoms, *grievance_flags])
        )
        if safety_emergency and safety_urgency == "critical":
            merged_urgency = "critical"
            merged_severity = "critical_emergency"
        elif escalate_required:
            merged_urgency = (
                "critical" if llm_decision.urgency_level == "critical" else "urgent"
            )
            merged_severity = (
                llm_decision.severity
                if llm_decision.severity in ("serious_matter", "critical_emergency")
                else ("serious_matter" if serious_grievance else "critical_emergency")
            )
        else:
            merged_urgency = llm_decision.urgency_level
            merged_severity = llm_decision.severity

        tool_calls = list(llm_decision.tool_calls)
        if escalate_required and not any(t.name == "flag_urgent_help_request" for t in tool_calls):
            tool_calls.append(
                LLMToolCall(
                    name="flag_urgent_help_request",
                    arguments={
                        "utterance_excerpt": user_utterance[:160],
                        "symptoms": merged_symptoms,
                        "urgency_level": merged_urgency,
                    },
                )
            )
        reply_text = llm_decision.reply_text
        if escalate_required and not llm_decision.is_emergency:
            rep_name = elder_context.get("representative_name") or "your caretaker"
            if style == "devanagari":
                reply_text = (
                    f"मैं आपकी पूरी बात समझ रहा हूँ और आप बिल्कुल अकेले नहीं हैं। "
                    f"यह एक गंभीर बात है, इसलिए मैं अभी आपकी कॉल और पूरी जानकारी {rep_name} को ट्रांसफर कर रहा हूँ।"
                )
            elif style == "hinglish":
                reply_text = (
                    f"Main aapki baat dil se samajh raha hoon, aap bilkul akele nahi hain. "
                    f"Yeh serious baat hai, main turant aapki call aur details {rep_name} ko transfer kar raha hoon."
                )
            else:
                reply_text = (
                    f"I hear you, and please know you are cared for and not alone. Because this is a serious matter, "
                    f"I am connecting you right now to {rep_name} along with all your details."
                )

        return CompanionTurnDecision(
            reply_text=reply_text,
            intent="emergency_transfer" if escalate_required else llm_decision.intent,
            detected_language=llm_decision.detected_language or detected_lang,
            severity=merged_severity,
            is_emergency=escalate_required,
            urgency_level=merged_urgency,
            detected_symptoms=merged_symptoms,
            grievance_summary=llm_decision.grievance_summary
            or (user_utterance[:200] if (serious_grievance or merged_severity == "moderate_grievance") else None),
            transfer_reason=llm_decision.transfer_reason
            or (
                f"Serious matter / emergency escalated: {', '.join(merged_symptoms)}"
                if escalate_required
                else None
            ),
            request_family_callback=llm_decision.request_family_callback,
            reminder_request=llm_decision.reminder_request,
            completed_reminder_ids=llm_decision.completed_reminder_ids,
            completed_routine_ids=llm_decision.completed_routine_ids,
            should_end_call=False if escalate_required else llm_decision.should_end_call,
            tool_calls=tool_calls,
        )

    def _build_structured_instruction(
        self,
        *,
        system_prompt: str,
        detected_lang: str,
        elder_context: dict[str, Any],
    ) -> str:
        context_blob = json.dumps(elder_context, ensure_ascii=False)
        return (
            f"{system_prompt}\n"
            f"Elder profile & care context: {context_blob}\n"
            f"Detected user turn language hint: {detected_lang}\n"
            "Instructions:\n"
            "1. Respond naturally, warmly, and conversationally like Gemini/ChatGPT acting as a loving, "
            "respectful family caretaker (2-4 soothing sentences, easy to listen to when read aloud).\n"
            "2. ALWAYS reply in the EXACT same language & script the elder spoke in (if they wrote/spoke Hindi in Devanagari, "
            "reply in respectful Devanagari Hindi with 'आप'; if Hinglish, reply in warm Hinglish; if English, reply in warm English).\n"
            "3. Console and validate any emotional pain, loneliness, family worry, or grievance gently before giving practical comfort.\n"
            "4. Use real context (reminders, preferred hospital, caretaker name) whenever relevant.\n"
            "5. Escalate (`is_emergency=true`, `severity='serious_matter'` or `'critical_emergency'`) whenever:\n"
            "   - There is a medical emergency (chest pain, breathing issue, fall, dizziness, bleeding, severe acute pain), OR\n"
            "   - There is a SERIOUS grievance/safety concern (elder abuse/mistreatment, neglect, withheld food/medicine, "
            "severe distress/self-harm, feeling unsafe, being lost, or asking urgently for a human caretaker).\n"
            "   When escalating, console them warmly and tell them you are transferring the call + details to their human caretaker immediately.\n"
            "6. For non-urgent emotional grievances (feeling ignored, lonely, mild upset), set `severity='moderate_grievance'`, "
            "provide a concise `grievance_summary` for caretaker awareness, and keep `is_emergency=false`.\n"
            "7. If the elder asks to set a reminder (e.g. medicine at 9 PM, walk at 7 AM), include "
            '"reminder_request": {"title": string, "reminder_type": "medication|checkup|custom", '
            '"time_hhmm": "HH:MM", "frequency": "daily|once|weekly"} (otherwise null) and confirm warmly.\n'
            "8. If the elder says or acknowledges they have already done or completed one or more tasks "
            "from `active_reminders` in elder_context (e.g. took medicine, ate food, drank water, finished walk), "
            'acknowledge it warmly and include their exact `id` strings in `"completed_reminder_ids": [string]` '
            "(otherwise `[]`).\n"
            "9. If the elder says or acknowledges they have completed one or more daily routines "
            "from `pending_routines` in elder_context (e.g. morning walk, hydration, yoga, medicine habit), "
            'acknowledge it warmly and include their exact `id` strings in `"completed_routine_ids": [string]` '
            "(otherwise `[]`).\n"
            "10. If `session_mode` is `proactive_checkin` and there are still unchecked items in "
            "`pending_routines` or `active_reminders`, gently ask the elder whether they have completed them yet.\n"
            "11. If the elder says goodbye or asks to end/hang up the call (e.g. 'bye', 'good night', 'talk later', "
            "'rakhta hoon', 'rakhti hoon', 'phone rakho', 'call kaat do'), say a warm farewell and set "
            '"should_end_call": true (otherwise false).\n'
            "Respond ONLY with a JSON object:\n"
            '{"reply_text": string, "detected_language": string, '
            '"intent": "companionship|grievance_support|reminder_query|health_query|family_callback|emergency_transfer", '
            '"severity": "normal|moderate_grievance|serious_matter|critical_emergency", '
            '"is_emergency": boolean, "urgency_level": "normal|urgent|critical", '
            '"detected_symptoms": [string], "grievance_summary": string|null, '
            '"transfer_reason": string|null, "request_family_callback": boolean, '
            '"reminder_request": object|null, "completed_reminder_ids": [string], '
            '"completed_routine_ids": [string], "should_end_call": boolean}.'
        )

    def _decision_from_dict(
        self, data: dict[str, Any], user_utterance: str, default_lang: str
    ) -> CompanionTurnDecision:
        severity = str(data.get("severity") or "normal")
        if severity not in ("normal", "moderate_grievance", "serious_matter", "critical_emergency"):
            severity = "normal"
        is_emergency = bool(data.get("is_emergency", False)) or severity in (
            "serious_matter",
            "critical_emergency",
        )
        symptoms = [str(s) for s in (data.get("detected_symptoms") or []) if s]
        callback = bool(data.get("request_family_callback", False))
        urgency = str(data.get("urgency_level") or ("critical" if severity == "critical_emergency" else ("urgent" if is_emergency else "normal")))
        if urgency not in ("normal", "urgent", "critical"):
            urgency = "urgent" if is_emergency else "normal"
        tool_calls: list[LLMToolCall] = []
        if is_emergency:
            tool_calls.append(
                LLMToolCall(
                    name="flag_urgent_help_request",
                    arguments={"utterance_excerpt": user_utterance[:160], "symptoms": symptoms},
                )
            )
        if callback:
            tool_calls.append(
                LLMToolCall(
                    name="request_family_callback",
                    arguments={"reason": "Elder requested family callback during conversation."},
                )
            )
        return CompanionTurnDecision(
            reply_text=str(data.get("reply_text") or "I am right here with you. Tell me how you are feeling."),
            intent=str(data.get("intent") or ("emergency_transfer" if is_emergency else "companionship")),
            detected_language=str(data.get("detected_language") or default_lang),
            severity=severity,
            is_emergency=is_emergency,
            urgency_level=urgency,
            detected_symptoms=symptoms,
            grievance_summary=data.get("grievance_summary"),
            transfer_reason=data.get("transfer_reason"),
            request_family_callback=callback,
            reminder_request=data.get("reminder_request") if isinstance(data.get("reminder_request"), dict) else None,
            completed_reminder_ids=[
                str(x).strip()
                for x in (data.get("completed_reminder_ids") or [])
                if str(x).strip()
            ]
            if isinstance(data.get("completed_reminder_ids"), list)
            else [],
            completed_routine_ids=[
                str(x).strip()
                for x in (data.get("completed_routine_ids") or [])
                if str(x).strip()
            ]
            if isinstance(data.get("completed_routine_ids"), list)
            else [],
            should_end_call=bool(data.get("should_end_call", False)),
            tool_calls=tool_calls,
        )

    async def _call_gemini(
        self,
        *,
        api_key: str,
        model: str,
        system_prompt: str,
        history: list[dict[str, str]],
        user_utterance: str,
        detected_lang: str,
        elder_context: dict[str, Any],
    ) -> CompanionTurnDecision | None:
        instruction = self._build_structured_instruction(
            system_prompt=system_prompt, detected_lang=detected_lang, elder_context=elder_context
        )
        contents = [
            {
                "role": "model" if turn["role"] == "assistant" else "user",
                "parts": [{"text": turn["content"]}],
            }
            for turn in history[-10:]
        ]
        contents.append({"role": "user", "parts": [{"text": user_utterance}]})
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
        try:
            async with httpx.AsyncClient(timeout=25.0) as client:
                resp = await client.post(
                    url,
                    headers={"x-goog-api-key": api_key},
                    json={
                        "systemInstruction": {"parts": [{"text": instruction}]},
                        "contents": contents,
                        "generationConfig": {"responseMimeType": "application/json", "temperature": 0.45},
                    },
                )
                resp.raise_for_status()
                body = resp.json()
            text = body["candidates"][0]["content"]["parts"][0]["text"]
            parsed = _extract_json_object(text)
            if parsed is None:
                logger.warning("Gemini returned non-JSON companion output; falling back.")
                return None
            return self._decision_from_dict(parsed, user_utterance, detected_lang)
        except (httpx.HTTPError, KeyError, IndexError, TypeError, ValueError) as exc:
            logger.warning("Gemini API call failed (%s: %s); falling back to local caretaker.", type(exc).__name__, exc)
            return None

    async def _call_openai(
        self,
        *,
        api_key: str,
        model: str,
        system_prompt: str,
        history: list[dict[str, str]],
        user_utterance: str,
        detected_lang: str,
        elder_context: dict[str, Any],
    ) -> CompanionTurnDecision | None:
        instruction = self._build_structured_instruction(
            system_prompt=system_prompt, detected_lang=detected_lang, elder_context=elder_context
        )
        messages: list[dict[str, str]] = [{"role": "system", "content": instruction}]
        for turn in history[-10:]:
            messages.append({"role": turn["role"], "content": turn["content"]})
        messages.append({"role": "user", "content": user_utterance})
        try:
            async with httpx.AsyncClient(timeout=25.0) as client:
                resp = await client.post(
                    "https://api.openai.com/v1/chat/completions",
                    headers={"Authorization": f"Bearer {api_key}"},
                    json={
                        "model": model,
                        "messages": messages,
                        "response_format": {"type": "json_object"},
                        "temperature": 0.45,
                    },
                )
                resp.raise_for_status()
                body = resp.json()
            text = body["choices"][0]["message"]["content"]
            parsed = _extract_json_object(text)
            if parsed is None:
                logger.warning("OpenAI returned non-JSON companion output; falling back.")
                return None
            return self._decision_from_dict(parsed, user_utterance, detected_lang)
        except (httpx.HTTPError, KeyError, IndexError, TypeError, ValueError) as exc:
            logger.warning("OpenAI API call failed (%s: %s); falling back to local caretaker.", type(exc).__name__, exc)
            return None

    def _local_caretaker_response(
        self,
        *,
        history: list[dict[str, str]],
        user_utterance: str,
        detected_lang: str,
        style: str,
        elder_context: dict[str, Any],
        safety_emergency: bool,
        safety_symptoms: list[str],
        safety_urgency: str,
        serious_grievance: bool,
        grievance_flags: list[str],
    ) -> CompanionTurnDecision:
        name = elder_context.get("preferred_name") or elder_context.get("display_name") or "ji"
        rep_name = elder_context.get("representative_name") or "your caretaker"
        rep_phone = elder_context.get("representative_phone_e164")
        reminders: list[str] = elder_context.get("reminders") or []
        hospital = elder_context.get("preferred_hospital")
        lower = user_utterance.lower()
        turn_index = sum(1 for h in history if h.get("role") == "user")

        if safety_emergency or serious_grievance:
            merged_flags = list(dict.fromkeys([*safety_symptoms, *grievance_flags]))
            flag_text = ", ".join(s.replace("_", " ") for s in merged_flags)
            severity = "critical_emergency" if safety_emergency and safety_urgency == "critical" else "serious_matter"
            urgency = "critical" if severity == "critical_emergency" else "urgent"
            if style == "devanagari":
                reply = (
                    f"{name} जी, कृपया घबराएँ नहीं—मैं आपकी पूरी बात सुन रहा हूँ और आपका पूरा ध्यान रख रहा हूँ। "
                    f"यह गंभीर बात है, इसलिए मैं अभी आपकी कॉल और आपकी पूरी जानकारी {rep_name} को ट्रांसफर कर रहा हूँ ताकि वे तुरंत आपकी मदद कर सकें।"
                )
            elif style == "hinglish":
                reply = (
                    f"{name} ji, bilkul ghabraiye mat—main aapke saath hoon aur aapki baat poori seriousness se samajh raha hoon. "
                    f"Main turant aapki call aur poori details {rep_name} ko transfer kar raha hoon taaki woh abhi aapki madad karein."
                )
            else:
                reply = (
                    f"Please take a slow breath, {name}—I hear how serious this is and you do not have to face it alone. "
                    f"I am transferring your call and full details to {rep_name} right now so they can take care of you personally."
                )
            return CompanionTurnDecision(
                reply_text=reply,
                intent="emergency_transfer",
                detected_language=detected_lang,
                severity=severity,
                is_emergency=True,
                urgency_level=urgency,
                detected_symptoms=merged_flags,
                grievance_summary=user_utterance[:220],
                transfer_reason=f"Escalated to human caretaker ({flag_text})",
                tool_calls=[
                    LLMToolCall(
                        name="flag_urgent_help_request",
                        arguments={
                            "utterance_excerpt": user_utterance[:160],
                            "symptoms": merged_flags,
                            "urgency_level": urgency,
                        },
                    )
                ],
            )

        if _MODERATE_GRIEVANCE_PATTERNS.search(user_utterance):
            if style == "devanagari":
                reply = (
                    f"{name} जी, आपकी बात सुनकर मुझे बहुत दुःख हुआ कि आपको ऐसा महसूस हो रहा है। "
                    f"आपका दिल बहुत कीमती है—मैं हमेशा आपकी बात सुनने के लिए यहाँ हूँ। "
                    f"मैंने आपकी यह बात {rep_name} तक पहुँचाने के लिए नोट कर ली है; क्या आप थोड़ा पानी पीकर आराम करेंगे और मुझे पूरा हाल बताएँगे?"
                )
            elif style == "hinglish":
                reply = (
                    f"{name} ji, aapki baat sunkar mujhe sach mein bura laga. Aap bilkul akela mehsoos mat kijiye, main hamesha aapki seva aur baat sunne ke liye hoon. "
                    f"Maine aapki chinta {rep_name} ke liye note kar li hai—thoda paani pi lijiye, aur batayein main aapka man halka karne ke liye kya kar sakta hoon?"
                )
            else:
                reply = (
                    f"I am really sorry you are feeling this way, {name}. Your feelings matter deeply, and I am right here listening with you. "
                    f"I have noted your concern for {rep_name} as well—please sit comfortably, have a sip of water, and tell me more about what happened."
                )
            return CompanionTurnDecision(
                reply_text=reply,
                intent="grievance_support",
                detected_language=detected_lang,
                severity="moderate_grievance",
                grievance_summary=user_utterance[:220],
                request_family_callback=True,
            )

        if any(kw in lower for kw in ("representative", "human", "caretaker", "call my", "talk to my", "family", "beta", "beti", "baat kara")):
            if style == "devanagari":
                reply = (
                    f"बिल्कुल {name} जी, मैं {rep_name} को संदेश भेज रहा हूँ कि आप उनसे अभी बात करना चाहते हैं।"
                    + (f" उनका नंबर {rep_phone} है।" if rep_phone else "")
                )
            elif style == "hinglish":
                reply = (
                    f"Bilkul {name} ji, main {rep_name} ko turant message bhej raha hoon ki aap unse baat karna chahte hain."
                    + (f" Unka phone number {rep_phone} hai." if rep_phone else "")
                )
            else:
                reply = (
                    f"Of course, {name}. I am letting {rep_name} know right now that you would like to speak with them."
                    + (f" Their contact number is {rep_phone}." if rep_phone else "")
                )
            return CompanionTurnDecision(
                reply_text=reply,
                intent="family_callback",
                detected_language=detected_lang,
                request_family_callback=True,
                tool_calls=[
                    LLMToolCall(
                        name="request_family_callback",
                        arguments={"reason": "Elder requested to speak with caretaker or family member."},
                    )
                ],
            )

        if any(kw in lower for kw in ("medicine", "tablet", "pill", "dawai", "reminder", "appointment", "doctor")):
            if reminders:
                rem_list = "; ".join(reminders[:3])
                if style == "devanagari":
                    reply = f"{name} जी, आपकी आने वाली दवाइयों और रिमाइंडर की सूची यह है: {rem_list}। क्या आपने आज समय पर दवाई और खाना खा लिया?"
                elif style == "hinglish":
                    reply = f"{name} ji, aapke upcoming reminders yeh hain: {rem_list}. Kya aapne aaj apni dawai aur khana time par le liya?"
                else:
                    reply = f"{name}, here are your upcoming care reminders: {rem_list}. Have you already taken your meal and water with them today?"
            else:
                if style == "devanagari":
                    reply = f"{name} जी, अभी कोई पेंडिंग रिमाइंडर सेव नहीं है। लेकिन अपना ध्यान ज़रूर रखें—क्या आपने समय पर खाना और दवाई ले ली?"
                elif style == "hinglish":
                    reply = f"{name} ji, abhi koi pending reminder saved nahi hai. Par aap apna dhyan rakhein—kya aapne khana aur dawai le li?"
                else:
                    reply = f"{name}, you have no pending medicine or appointment reminders saved right now. Have you been able to eat well and rest today?"
            return CompanionTurnDecision(
                reply_text=reply,
                intent="reminder_query",
                detected_language=detected_lang,
            )

        if any(kw in lower for kw in ("hospital", "clinic", "health", "pain", "dard", "sick", "tabiyat", "tired", "thak", "fever", "bukhar")):
            hosp_note = f" (Preferred hospital: {hospital})" if hospital else ""
            if style == "devanagari":
                reply = (
                    f"{name} जी, अपनी सेहत के बारे में बताने के लिए धन्यवाद। कृपया अभी थोड़ा आराम करें और हल्का गरम पानी पिएँ। "
                    f"अगर तकलीफ़ ज़्यादा बढ़े तो तुरंत मुझे बताइएगा, मैं बिना देर किए {rep_name} से आपकी बात करा दूँगा।"
                )
            elif style == "hinglish":
                reply = (
                    f"{name} ji, apni tabiyat ke baare me batane ke liye shukriya. Abhi thoda aaram kijiye aur paani pijiye. "
                    f"Agar dard ya takleef badhti lage to turant batayein, main bina der kiye {rep_name} ko connect kar doonga."
                )
            else:
                reply = (
                    f"Thank you for sharing how your body feels, {name}.{hosp_note} Please rest comfortably and keep hydrated. "
                    f"If anything feels worse or worrying at all, tell me right away and I will connect {rep_name} immediately."
                )
            return CompanionTurnDecision(
                reply_text=reply,
                intent="health_query",
                detected_language=detected_lang,
            )

        if any(kw in lower for kw in ("hello", "hi", "namaste", "hey", "good morning", "good evening", "kaise ho")):
            if style == "devanagari":
                reply = f"नमस्ते {name} जी! आपका साथी आपके साथ है। बताइए आज आपकी तबीयत कैसी है, और क्या आपने सुबह का नाश्ता या खाना खा लिया?"
            elif style == "hinglish":
                reply = f"Namaste {name} ji! Main Saathi hoon, bilkul aapke paas hoon. Aaj aapki tabiyat kaisi hai aur din kaisa guzar raha hai?"
            else:
                reply = f"Namaste {name}! I am Saathi, right here with you. How are you feeling today, and have you had enough rest and water?"
            return CompanionTurnDecision(
                reply_text=reply,
                intent="companionship",
                detected_language=detected_lang,
            )

        if style == "devanagari":
            prompts = [
                f"जी {name} जी, मैं आपकी पूरी बात बहुत ध्यान से सुन रहा हूँ। आप मुझे खुलकर बताइए—क्या कोई बात आपको परेशान कर रही है या आज किसी मदद की ज़रूरत है?",
                f"मैं यहीं हूँ {name} जी, आराम से अपनी बात कहिए। आपकी सेहत और मन की शांति मेरे लिए सबसे ज़रूरी है—बताइए मैं अभी आपकी क्या मदद करूँ?",
            ]
            reply = prompts[turn_index % len(prompts)]
        elif style == "hinglish":
            prompts = [
                f"Ji {name} ji, main aapki baat poore dhyan se sun raha hoon. Aap bina jhijhak batayein—koi takleef, shikayat ya kisi madad ki zaroorat ho to main yahin hoon.",
                f"Main bilkul aapke saath hoon {name} ji. Aaj aap kaisa mehsoos kar rahe hain—kya aapne khana khaya aur aaram kiya?",
            ]
            reply = prompts[turn_index % len(prompts)]
        else:
            prompts = [
                f"I am listening carefully, {name}. Please feel completely comfortable sharing what is on your mind—whether about your health, family, or anything bothering you.",
                f"I am right here beside you, {name}. Tell me a little more about how your day is going or if anything is troubling you so I can help.",
            ]
            reply = prompts[turn_index % len(prompts)]

        return CompanionTurnDecision(
            reply_text=reply,
            intent="companionship",
            detected_language=detected_lang,
        )
