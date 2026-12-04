import type { Metadata } from "next";
import type { ReactNode } from "react";
import "./globals.css";

export const metadata: Metadata = {
  title: "Заметки плюс — Android-блокнот с радионяней",
  description:
    "Исходный код, инструкция по сборке через GitHub Actions и настройке сервера для Android-приложения «Заметки плюс».",
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="ru">
      <body className="bg-slate-100 text-slate-900 antialiased">{children}</body>
    </html>
  );
}
