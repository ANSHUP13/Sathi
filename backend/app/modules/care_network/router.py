import uuid

from fastapi import APIRouter, Depends, Response, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.permissions import (
    ActorContext,
    ElderAccessContext,
    get_current_actor,
    resolve_elder_access,
)
from app.infrastructure.database.session import get_db
from app.modules.care_network import service
from app.modules.care_network.schemas import (
    CareContactInput,
    CareContactListResponse,
    CareContactPatch,
    CareContactResponse,
    CareRelationshipListResponse,
    CareRelationshipResponse,
    CreateCareInvitationRequest,
    ElderDetailsPatch,
    ElderDetailsResponse,
    LinkedElderListResponse,
    LinkedElderResponse,
    LinkElderRequest,
    UpdateCarePermissionsRequest,
    UpdateLinkedElderRequest,
)

router = APIRouter(tags=["Care Network & Contacts"])


@router.get("/elders/{elder_id}/care-network", response_model=CareRelationshipListResponse)
async def list_care_network(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CareRelationshipListResponse:
    return CareRelationshipListResponse(items=await service.list_relationships(db, access))


@router.post(
    "/elders/{elder_id}/care-network/invitations",
    response_model=CareRelationshipResponse,
    status_code=status.HTTP_201_CREATED,
)
async def invite_caretaker(
    payload: CreateCareInvitationRequest,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CareRelationshipResponse:
    return await service.create_invitation(db, access, payload)


@router.get("/care-network/elders", response_model=LinkedElderListResponse)
async def list_linked_elders(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> LinkedElderListResponse:
    return LinkedElderListResponse(items=await service.list_my_linked_elders(db, actor))


@router.post(
    "/care-network/link-elder",
    response_model=LinkedElderResponse,
    status_code=status.HTTP_201_CREATED,
)
async def link_elder(
    payload: LinkElderRequest,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> LinkedElderResponse:
    return await service.link_elder_by_contact(db, actor, payload)


@router.patch("/care-network/elders/{relationship_id}", response_model=LinkedElderResponse)
async def update_linked_elder(
    relationship_id: uuid.UUID,
    payload: UpdateLinkedElderRequest,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> LinkedElderResponse:
    return await service.update_my_linked_elder(db, actor, relationship_id, payload)


@router.get("/elders/{elder_id}/details", response_model=ElderDetailsResponse)
async def get_elder_details(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> ElderDetailsResponse:
    return await service.get_elder_details(db, access)


@router.patch("/elders/{elder_id}/details", response_model=ElderDetailsResponse)
async def patch_elder_details(
    payload: ElderDetailsPatch,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> ElderDetailsResponse:
    return await service.update_elder_details(db, access, payload)


@router.get("/care-network/invitations", response_model=CareRelationshipListResponse)
async def list_invitations(
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> CareRelationshipListResponse:
    return CareRelationshipListResponse(items=await service.list_my_invitations(db, actor))


@router.post("/care-network/invitations/{id}/accept", response_model=CareRelationshipResponse)
async def accept_invitation(
    id: uuid.UUID,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> CareRelationshipResponse:
    return await service.respond_to_invitation(db, actor, id, accept=True)


@router.post("/care-network/invitations/{id}/decline", response_model=CareRelationshipResponse)
async def decline_invitation(
    id: uuid.UUID,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> CareRelationshipResponse:
    return await service.respond_to_invitation(db, actor, id, accept=False)


@router.patch(
    "/elders/{elder_id}/care-network/{id}/permissions",
    response_model=CareRelationshipResponse,
)
async def patch_permissions(
    id: uuid.UUID,
    payload: UpdateCarePermissionsRequest,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CareRelationshipResponse:
    return await service.update_permissions(db, access, id, payload)


@router.delete("/elders/{elder_id}/care-network/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_relationship(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> Response:
    await service.revoke_relationship(db, access, id)
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get("/elders/{elder_id}/care-contacts", response_model=CareContactListResponse)
async def list_care_contacts(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CareContactListResponse:
    return CareContactListResponse(items=await service.list_contacts(db, access))


@router.post(
    "/elders/{elder_id}/care-contacts",
    response_model=CareContactResponse,
    status_code=status.HTTP_201_CREATED,
)
async def create_care_contact(
    payload: CareContactInput,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CareContactResponse:
    return await service.create_contact(db, access, payload)


@router.patch("/elders/{elder_id}/care-contacts/{id}", response_model=CareContactResponse)
async def patch_care_contact(
    id: uuid.UUID,
    payload: CareContactPatch,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> CareContactResponse:
    return await service.update_contact(db, access, id, payload)


@router.delete("/elders/{elder_id}/care-contacts/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def remove_care_contact(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> Response:
    await service.delete_contact(db, access, id)
    return Response(status_code=status.HTTP_204_NO_CONTENT)
