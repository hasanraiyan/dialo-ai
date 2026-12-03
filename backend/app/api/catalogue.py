from typing import Annotated, cast

from fastapi import APIRouter, Depends, HTTPException, Request

from app.auth.http import Db
from app.catalogue.schemas import PublicID, PublicModel
from app.catalogue.service import Catalogue, ModelUnavailable

router = APIRouter(prefix="/api/v1/models", tags=["catalogue"])


def get_catalogue(request: Request) -> Catalogue:
    return cast(Catalogue, request.app.state.catalogue)


Catalog = Annotated[Catalogue, Depends(get_catalogue)]


@router.get("")
async def list_models(db: Db, catalogue: Catalog) -> list[PublicModel]:
    return await catalogue.list(db)


@router.get("/{model_id}")
async def get_model(model_id: PublicID, db: Db, catalogue: Catalog) -> PublicModel:
    try:
        return await catalogue.get(db, model_id)
    except ModelUnavailable:
        raise HTTPException(404) from None
