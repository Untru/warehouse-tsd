from __future__ import annotations

import hashlib
import io
from pathlib import Path

try:
    from PIL import Image, ImageDraw
except ImportError:  # pragma: no cover
    Image = None  # type: ignore
    ImageDraw = None  # type: ignore


class MediaStore:
    """Хранилище изображений товаров с авто-конвертацией в WebP (thumb 160x160 и preview 800x800)."""

    def __init__(self, media_dir: Path) -> None:
        self.media_dir = media_dir
        self.media_dir.mkdir(parents=True, exist_ok=True)

    def save_product_image(self, sku_id: str, raw_bytes: bytes) -> str:
        """Конвертирует загруженное фото в thumb.webp и preview.webp, возвращает sha256-хеш."""
        safe_sku = "".join(c if c.isalnum() or c in "-_" else "_" for c in sku_id)
        sku_dir = self.media_dir / safe_sku
        sku_dir.mkdir(parents=True, exist_ok=True)

        if Image is not None:
            with Image.open(io.BytesIO(raw_bytes)) as img:
                rgb = img.convert("RGB")
                thumb = rgb.copy()
                thumb.thumbnail((160, 160))
                thumb_buf = io.BytesIO()
                thumb.save(thumb_buf, format="WEBP", quality=80)

                preview = rgb.copy()
                preview.thumbnail((800, 800))
                preview_buf = io.BytesIO()
                preview.save(preview_buf, format="WEBP", quality=84)

                thumb_bytes = thumb_buf.getvalue()
                preview_bytes = preview_buf.getvalue()
        else:
            thumb_bytes = raw_bytes
            preview_bytes = raw_bytes

        (sku_dir / "thumb.webp").write_bytes(thumb_bytes)
        (sku_dir / "preview.webp").write_bytes(preview_bytes)
        return hashlib.sha256(preview_bytes).hexdigest()[:16]

    def generate_placeholder_image(self, sku_id: str, label: str, accent_rgb: tuple[int, int, int]) -> str:
        """Генерирует аккуратную тестовую WebP-картинку товара для демо/сида."""
        if Image is None:
            return self.save_product_image(sku_id, b"placeholder")
        img = Image.new("RGB", (320, 320), color=(244, 246, 250))
        draw = ImageDraw.Draw(img)
        draw.rounded_rectangle((24, 24, 296, 296), radius=28, fill=accent_rgb)
        draw.rounded_rectangle((46, 46, 274, 210), radius=18, fill=(255, 255, 255))
        # Изображение коробки/товара
        draw.rectangle((110, 82, 210, 174), outline=accent_rgb, width=6)
        draw.line((110, 114, 210, 114), fill=accent_rgb, width=5)
        draw.line((160, 82, 160, 114), fill=accent_rgb, width=5)
        draw.text((48, 232), label[:26], fill=(255, 255, 255))
        buf = io.BytesIO()
        img.save(buf, format="PNG")
        return self.save_product_image(sku_id, buf.getvalue())

    def read_image(self, sku_id: str, variant: str) -> tuple[bytes, str] | None:
        if variant not in ("thumb.webp", "preview.webp"):
            return None
        safe_sku = "".join(c if c.isalnum() or c in "-_" else "_" for c in sku_id)
        path = self.media_dir / safe_sku / variant
        if not path.exists():
            return None
        data = path.read_bytes()
        etag = f'"{hashlib.sha256(data).hexdigest()[:16]}"'
        return data, etag
