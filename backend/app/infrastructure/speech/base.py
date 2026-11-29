from abc import ABC, abstractmethod
from collections.abc import AsyncIterator


class SpeechToTextProvider(ABC):
    """Provider abstraction for streaming speech recognition."""

    @abstractmethod
    async def transcribe_audio(self, audio_bytes: bytes, language: str) -> str:
        """Transcribe a finalized user speech utterance."""


class TextToSpeechProvider(ABC):
    """Provider abstraction for streaming speech synthesis."""

    @abstractmethod
    def synthesize_stream(self, text: str, language: str) -> AsyncIterator[bytes]:
        """Yield synthesized audio chunks for a response sentence."""


class StubSTTProvider(SpeechToTextProvider):
    async def transcribe_audio(self, audio_bytes: bytes, language: str) -> str:
        try:
            decoded = audio_bytes.decode("utf-8").strip()
            return decoded or f"[{language} speech]"
        except UnicodeDecodeError:
            return f"[{language} audio {len(audio_bytes)} bytes]"


class StubTTSProvider(TextToSpeechProvider):
    async def synthesize_stream(self, text: str, language: str) -> AsyncIterator[bytes]:
        payload = f"[{language}] {text}".encode()
        yield payload
