"""Graceful shutdown for this checkout only. No HTTP management routes."""
import asyncio
import os
from pathlib import Path
import uvicorn

base = Path(__file__).resolve().parents[2] / ".run"
base.mkdir(exist_ok=True)
marker = base / "backend.pid"
stop = base / ("stop-" + str(os.getpid()))


async def main():
    server = uvicorn.Server(uvicorn.Config(
        "app.main:app", host="127.0.0.1", port=8000, access_log=False,
        timeout_graceful_shutdown=10,
    ))
    worker = asyncio.create_task(server.serve())
    while not server.started and not worker.done():
        await asyncio.sleep(.1)
    if not server.started:
        return await worker
    marker.write_text(str(os.getpid()), encoding="ascii")
    try:
        while not worker.done():
            if stop.exists():
                server.should_exit = True
                break
            await asyncio.sleep(.4)
        await worker
    finally:
        stop.unlink(missing_ok=True)
        if marker.exists() and marker.read_text().strip() == str(os.getpid()):
            marker.unlink()


if __name__ == "__main__":
    asyncio.run(main())
