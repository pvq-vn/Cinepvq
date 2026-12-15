import { NextRequest, NextResponse } from "next/server";
import { requireAdminUser } from "@/lib/auth/admin";
import { queryPg } from "@/lib/db";

export const dynamic = "force-dynamic";

export async function GET(request: NextRequest) {
  const auth = await requireAdminUser(request);
  if (auth.errorResponse) return auth.errorResponse;

  try {
    const res = await queryPg<{
      id: string;
      user_id: string | null;
      title: string;
      message: string;
      link: string | null;
      is_read: boolean;
      created_at: string;
      email: string | null;
    }>(
      `SELECT
        n.id,
        n.user_id,
        n.title,
        n.message,
        n.link,
        n.is_read,
        n.created_at,
        u.email
       FROM public.notifications n
       LEFT JOIN public.users u ON u.id = n.user_id
       ORDER BY n.created_at DESC
       LIMIT 60`
    );

    return NextResponse.json({
      status: true,
      notifications: res.rows.map((r) => ({
        ...r,
        type: "system",
        movie_slug: r.link?.startsWith("/phim/") ? r.link.replace(/^\/phim\//, "") : null,
      })),
    });
  } catch (err) {
    return NextResponse.json(
      {
        status: false,
        message: err instanceof Error ? err.message : "Failed to load notifications",
      },
      { status: 500 }
    );
  }
}

export async function POST(request: NextRequest) {
  const auth = await requireAdminUser(request);
  if (auth.errorResponse) return auth.errorResponse;

  try {
    const body = await request.json();
    const { title, message, movieSlug = null, targetUserId = "all" } = body;

    if (!title?.trim() || !message?.trim()) {
      return NextResponse.json(
        { status: false, message: "Vui lòng nhập đầy đủ tiêu đề và nội dung thông báo." },
        { status: 400 }
      );
    }

    const cleanSlug =
      typeof movieSlug === "string"
        ? movieSlug.trim().replace(/^\/+|\/+$/g, "").replace(/^phim\//, "")
        : "";
    const link = cleanSlug ? `/phim/${cleanSlug}` : null;

    if (targetUserId === "all") {
      const insertRes = await queryPg(
        `INSERT INTO public.notifications (user_id, title, message, link)
         SELECT id, $1, $2, $3 FROM public.users`,
        [title.trim(), message.trim(), link]
      );
      return NextResponse.json({
        status: true,
        message: `Đã phát thông báo hệ thống tới toàn bộ (${insertRes.rowCount || 0}) người dùng!`,
      });
    } else {
      await queryPg(
        `INSERT INTO public.notifications (user_id, title, message, link)
         VALUES ($1, $2, $3, $4)`,
        [targetUserId, title.trim(), message.trim(), link]
      );
      return NextResponse.json({
        status: true,
        message: "Đã gửi thông báo tới người dùng.",
      });
    }
  } catch (err) {
    return NextResponse.json(
      {
        status: false,
        message: err instanceof Error ? err.message : "Failed to broadcast notification",
      },
      { status: 500 }
    );
  }
}
