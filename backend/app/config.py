"""Only the project environment may configure the official DeepSeek connection."""
from pathlib import Path
import os
from dotenv import load_dotenv

ROOT = Path(__file__).resolve().parents[1]
ENV_FILE = ROOT / ".env"
ENDPOINT = "https://api.deepseek.com/chat/completions"
DEFAULT = "deepseek-flash"
MODELS = (DEFAULT, "deepseek-v4-pro")


def initialize():
    if not ENV_FILE.exists():
        try:
            with ENV_FILE.open("x", encoding="utf8") as out:
                out.write(f"MINGLU_CHAT_URL={ENDPOINT}\nMINGLU_MODEL={DEFAULT}\nMINGLU_API_KEY=\n")
        except FileExistsError:
            pass
        except PermissionError:
            return
    load_dotenv(ENV_FILE, override=False, encoding="utf-8-sig", interpolate=False)


def path(key, fallback):
    return (ROOT / (os.getenv(key) or fallback)).expanduser().resolve()


def model():
    return os.environ.get("MINGLU_MODEL", DEFAULT).strip()


def issue():
    if os.getenv("MINGLU_ACCOUNTS_ONLY") == "1":
        return "AI_DISABLED"
    if os.getenv("MINGLU_CHAT_URL", ENDPOINT).strip() != ENDPOINT or model() not in MODELS:
        return "MODEL_CONFIG_INVALID"
    key = os.getenv("MINGLU_API_KEY","").strip()
    if not key:
        return "MODEL_NOT_CONFIGURED"
    if not key.isascii() or not key.isprintable() or " " in key:
        return "DEEPSEEK_AUTH"
    return None


def settings():
    if issue():
        return None
    return ENDPOINT, model(), os.environ["MINGLU_API_KEY"].strip(), "remote"

