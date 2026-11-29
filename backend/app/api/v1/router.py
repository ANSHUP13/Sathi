from fastapi import APIRouter

from app.modules.care_network.router import router as care_network_router
from app.modules.consent.router import router as consent_router
from app.modules.conversation.router import router as conversation_router
from app.modules.emergency.router import router as emergency_router
from app.modules.family_engagement.router import router as family_engagement_router
from app.modules.health_management.router import router as health_router
from app.modules.identity.router import router as identity_router
from app.modules.notifications.router import router as notifications_router
from app.modules.routines.router import router as routines_router
from app.modules.subscriptions.router import router as subscriptions_router
from app.modules.users.router import router as users_router
from app.modules.voice_companion.router import router as voice_companion_router
from app.modules.wellness.router import router as wellness_router

api_v1_router = APIRouter()
api_v1_router.include_router(identity_router)
api_v1_router.include_router(users_router)
api_v1_router.include_router(consent_router)
api_v1_router.include_router(care_network_router)
api_v1_router.include_router(voice_companion_router)
api_v1_router.include_router(conversation_router)
api_v1_router.include_router(wellness_router)
api_v1_router.include_router(routines_router)
api_v1_router.include_router(health_router)
api_v1_router.include_router(family_engagement_router)
api_v1_router.include_router(emergency_router)
api_v1_router.include_router(notifications_router)
api_v1_router.include_router(subscriptions_router)
