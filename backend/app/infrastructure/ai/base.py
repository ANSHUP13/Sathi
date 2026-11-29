from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from typing import Any


@dataclass(frozen=True)
class LLMToolCall:
    name: str
    arguments: dict[str, Any]


@dataclass(frozen=True)
class LLMResponse:
    text: str
    tool_calls: list[LLMToolCall] = field(default_factory=list)


@dataclass(frozen=True)
class ConversationOutcomeExtraction:
    summary: str
    mood_signal: int | None
    energy_signal: int | None
    loneliness_signal: bool
    reported_concerns: list[str]
    requested_family_callback: bool
    candidate_memories: list[dict[str, str]]


class LLMProvider(ABC):
    """Provider abstraction for conversational responses and post-call extraction."""

    @abstractmethod
    async def generate_turn(
        self,
        *,
        system_prompt: str,
        history: list[dict[str, str]],
        user_utterance: str,
        language: str,
    ) -> LLMResponse:
        """Generate a bounded conversational response and optional guardrail tool calls."""

    @abstractmethod
    async def extract_outcome(
        self, *, transcript_text: str, language: str
    ) -> ConversationOutcomeExtraction:
        """Extract structured wellness signals and up to 3 candidate memories."""


class StubLLMProvider(LLMProvider):
    """Deterministic conversational AI stub for tests and local runtime."""

    async def generate_turn(
        self,
        *,
        system_prompt: str,
        history: list[dict[str, str]],
        user_utterance: str,
        language: str,
    ) -> LLMResponse:
        lower = user_utterance.lower()
        tool_calls: list[LLMToolCall] = []

        if any(kw in lower for kw in ("emergency", "help me", "sos", "urgent", "fell")):
            tool_calls.append(
                LLMToolCall(
                    name="flag_urgent_help_request",
                    arguments={"utterance_excerpt": user_utterance[:160]},
                )
            )
            reply = "I am alerting your family contact right away. Please stay safe."
        elif "call my" in lower or "talk to my" in lower:
            tool_calls.append(
                LLMToolCall(
                    name="request_family_callback",
                    arguments={"reason": "Elder requested family callback during conversation."},
                )
            )
            reply = "I will let your family know you would like to speak with them."
        else:
            reply = f"Thank you for sharing. I am glad we are talking today ({language})."

        return LLMResponse(text=reply, tool_calls=tool_calls)

    async def extract_outcome(
        self, *, transcript_text: str, language: str
    ) -> ConversationOutcomeExtraction:
        lower = transcript_text.lower()
        lonely = "lonely" in lower or "alone" in lower
        callback = "call my" in lower or "talk to my" in lower
        concerns = ["Reported feeling lonely"] if lonely else []
        memories: list[dict[str, str]] = []
        if "garden" in lower:
            memories.append({"memory_type": "interest", "memory_content": "Enjoys gardening"})
        return ConversationOutcomeExtraction(
            summary=f"Warm check-in conversation conducted in {language}.",
            mood_signal=2 if lonely else 4,
            energy_signal=3,
            loneliness_signal=lonely,
            reported_concerns=concerns,
            requested_family_callback=callback,
            candidate_memories=memories[:3],
        )
