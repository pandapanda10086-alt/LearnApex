from typing import Literal
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

from assessment import build

app = FastAPI(title="LearnApex Algorithm")


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "UP"}


class Question(BaseModel):
    id: str = Field(pattern=r"^[0-9]+$")
    difficulty: int = Field(ge=1, le=5)
    groups: list[list[int]]


class BuildRequest(BaseModel):
    inputDigest: str = Field(pattern=r"^[a-f0-9]{64}$")
    depth: int = Field(ge=1, le=10)
    mode: Literal["ADAPTIVE", "FIXED"] = "ADAPTIVE"
    questions: list[Question] = Field(min_length=1, max_length=150)


@app.post("/internal/assessment/build")
def assessment(request: BuildRequest):
    try:
        return build([q.model_dump() for q in request.questions], request.depth, request.inputDigest, request.mode)
    except ValueError as error:
        raise HTTPException(422, detail=str(error)) from error


from recommend import train


class Signal(BaseModel):
    user: str
    course: str
    progress: int = Field(ge=0, le=100)


@app.post("/internal/recommend/train")
def recommendation(events: list[Signal]):
    return train([event.model_dump() for event in events])
