from fastapi import FastAPI

app = FastAPI(title="LearnApex Algorithm")


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "UP"}
