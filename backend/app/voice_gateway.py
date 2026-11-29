import uuid

from fastapi import Depends, FastAPI, WebSocket, WebSocketDisconnect
from sqlalchemy.ext.asyncio import AsyncSession

from app.infrastructure.ai.base import LLMProvider, StubLLMProvider
from app.infrastructure.database.models import CallStatus, VoiceCall
from app.infrastructure.database.outbox import OutboxRepository
from app.infrastructure.database.session import get_db
from app.infrastructure.speech.base import (
    SpeechToTextProvider,
    StubSTTProvider,
    StubTTSProvider,
    TextToSpeechProvider,
)
from app.modules.conversation.context import build_call_context_bundle
from app.modules.voice_companion.state_machine import VoiceCallStateMachine

app = FastAPI(title="Saathi Voice Media Gateway", version="0.1.0")


def get_stt_provider() -> SpeechToTextProvider:
    return StubSTTProvider()


def get_tts_provider() -> TextToSpeechProvider:
    return StubTTSProvider()


def get_llm_provider() -> LLMProvider:
    return StubLLMProvider()


@app.get("/healthz")
async def healthz() -> dict[str, str]:
    return {"status": "ok"}


@app.websocket("/internal/voice/stream/{voice_call_id}")
async def voice_stream_endpoint(
    websocket: WebSocket,
    voice_call_id: str,
    db: AsyncSession = Depends(get_db),
    stt: SpeechToTextProvider = Depends(get_stt_provider),
    tts: TextToSpeechProvider = Depends(get_tts_provider),
    llm: LLMProvider = Depends(get_llm_provider),
) -> None:
    """Dedicated low-latency WebSocket runtime for streaming STT -> LLM -> TTS turns."""
    await websocket.accept()
    try:
        call_uuid = uuid.UUID(voice_call_id)
    except ValueError:
        await websocket.close(code=1008)
        return

    call = await db.get(VoiceCall, call_uuid)
    if call is None:
        await websocket.close(code=1008)
        return

    bundle = await build_call_context_bundle(db, call.elder_user_id)
    if call.status == CallStatus.ANSWERED:
        VoiceCallStateMachine.transition(
            db, call, CallStatus.IN_CONVERSATION, event_source="voice_gateway"
        )
        await db.commit()

    history: list[dict[str, str]] = []
    try:
        while True:
            audio_chunk = await websocket.receive_bytes()
            utterance = await stt.transcribe_audio(audio_chunk, bundle.language)
            llm_reply = await llm.generate_turn(
                system_prompt=bundle.system_prompt,
                history=history[-6:],
                user_utterance=utterance,
                language=bundle.language,
            )
            history.append({"role": "user", "content": utterance})
            history.append({"role": "assistant", "content": llm_reply.text})

            for tool_call in llm_reply.tool_calls:
                if tool_call.name == "flag_urgent_help_request":
                    if call.status == CallStatus.IN_CONVERSATION:
                        VoiceCallStateMachine.transition(
                            db,
                            call,
                            CallStatus.ESCALATION_REQUIRED,
                            event_source="voice_gateway_tool",
                            payload=tool_call.arguments,
                        )
                    OutboxRepository(db).add_event(
                        aggregate_type="voice_call",
                        aggregate_id=call.id,
                        event_type="UrgentHelpFlagged",
                        payload={
                            "voice_call_id": str(call.id),
                            "elder_user_id": str(call.elder_user_id),
                            **tool_call.arguments,
                        },
                    )
                    await db.commit()

            async for audio_out in tts.synthesize_stream(llm_reply.text, bundle.language):
                await websocket.send_bytes(audio_out)
    except WebSocketDisconnect:
        return
