const features = [
  ["Заметки", "Создание, редактирование, поиск, удаление с подтверждением. Всё хранится на телефоне (Room), интернет не нужен."],
  ["Радионяня", "Второй телефон слушает звук с первого в реальном времени: WebRTC, Opus 48 кГц, моно, адаптивный битрейт."],
  ["Локальный режим", "Одна Wi-Fi сеть: обнаружение через NSD / mDNS или ручной ввод IP:порт. Ни сервер, ни интернет не нужны."],
  ["Удалённый режим", "Разные сети: прямое соединение (IPv6, публичный IPv4, проброс порта) либо собственный TURN — с явной пометкой в интерфейсе."],
  ["Безопасная пара", "QR-код или текст, ключи создаются на устройствах, код сверки на обоих телефонах, AES-256-GCM для сигналинга и команд."],
  ["PIN-код", "Вход в панель, остановка звука, записи, геолокации и удаление пары — только после PIN (PBKDF2, блокировка после ошибок)."],
  ["Запись и геолокация", "Запись по отдельным командам «Начать» и «Остановить», координаты с точностью и временем, одновременно со звуком."],
  ["Честный статус", "Нет фиктивного «Подключено»; ретрансляция через TURN всегда видна; микрофон всегда отображается в уведомлении Android."],
];

const verified: [string, string, string][] = [
  ["Компиляция Kotlin, Debug и Release APK (AGP 9.5.3, Gradle 9.9.3, compileSdk 37.2)", "Выполнено в окружении разработки", "ok"],
  ["42 unit-теста (криптография, PIN, конверт сообщений, команды, сеть, SDP, пара)", "Пройдены автоматически", "ok"],
  ["Дымовой тест signaling-сервера (комнаты, авторизация, ретрансляция, TURN-данные)", "Пройден автоматически", "ok"],
  ["Android Lint и проверка манифеста", "Выполняется при каждой сборке в GitHub Actions", "ok"],
  ["Инструментальные тесты UI (заметки, вход по PIN)", "Написаны, запускаются на эмуляторе в GitHub Actions; здесь не запускались", "pending"],
  ["Передача звука между двумя телефонами, NSD, WebRTC, запись, геолокация, Foreground Service", "Требуют двух физических устройств — не проверялись", "device"],
  ["Удалённый режим: разные сети, CGNAT, TURN", "Требуют VPS и реальных сетей — не проверялись", "device"],
  ["Прямое соединение через интернет", "Требует IPv6 или проброса порта на роутере", "router"],
];

const badge: Record<string, string> = {
  ok: "bg-emerald-100 text-emerald-800",
  pending: "bg-sky-100 text-sky-800",
  device: "bg-amber-100 text-amber-900",
  router: "bg-rose-100 text-rose-800",
};

const steps = [
  "Создайте репозиторий на GitHub (New repository) и загрузите в него содержимое проекта целиком: папки android, server, .github и файл README.md.",
  "Откройте вкладку Actions и дождитесь завершения workflow «Android build» (или запустите вручную: Run workflow).",
  "Откройте завершённый запуск и в разделе Artifacts скачайте zametki-plus-debug-apk (и zametki-plus-release-apk).",
  "Разрешите установку из неизвестных источников и установите APK на оба телефона.",
  "Раздел радионяни открывается из меню заметок («Радионяня») или пятью быстрыми нажатиями на строку со счётчиком заметок. Задайте PIN.",
  "На первом телефоне: «Создать пару», на втором: «Подключиться к устройству» → сканирование QR. Сверьте код на обоих экранах.",
];

export default function HomePage() {
  return (
    <main className="mx-auto w-full max-w-5xl px-5 py-10 sm:py-14">
      <header className="rounded-3xl bg-white p-8 shadow-[0_24px_60px_rgba(16,24,40,0.12)] sm:p-12">
        <p className="m-0 text-sm uppercase tracking-[0.08em] text-slate-600">Android · Kotlin · Jetpack Compose · WebRTC</p>
        <h1 className="mt-3 text-[clamp(2rem,5vw,3.25rem)] font-semibold leading-[1.05] text-slate-950">Заметки плюс</h1>
        <p className="mt-4 max-w-3xl text-base text-slate-700">
          Блокнот для Android со встроенной радионяней: один телефон передаёт звук, второй слушает его, показывает местоположение и
          управляет записью. Приложение собирается онлайн через GitHub Actions — устанавливать Android Studio не нужно.
        </p>
        <p className="mt-4 text-sm text-slate-600">
          Эта страница — справочная витрина проекта. Само приложение и серверная часть находятся в папках <code>android/</code> и{" "}
          <code>server/</code>; подробная инструкция — в <code>README.md</code>.
        </p>
      </header>

      <section aria-labelledby="f" className="mt-8">
        <h2 id="f" className="text-2xl font-semibold">Возможности</h2>
        <div className="mt-4 grid gap-4 sm:grid-cols-2">
          {features.map(([t, d]) => (
            <article key={t} className="rounded-2xl bg-white p-5 shadow-sm">
              <h3 className="m-0 text-lg font-semibold text-slate-950">{t}</h3>
              <p className="mt-2 text-sm text-slate-700">{d}</p>
            </article>
          ))}
        </div>
      </section>

      <section aria-labelledby="s" className="mt-10">
        <h2 id="s" className="text-2xl font-semibold">Как получить и установить приложение</h2>
        <ol className="mt-4 list-decimal space-y-3 rounded-2xl bg-white p-6 pl-10 text-sm text-slate-800 shadow-sm">
          {steps.map((s) => (<li key={s}>{s}</li>))}
        </ol>
      </section>

      <section aria-labelledby="v" className="mt-10">
        <h2 id="v" className="text-2xl font-semibold">Что проверено, а что нет</h2>
        <p className="mt-2 text-sm text-slate-700">Сборка не доказывает работу всех функций. Ниже — фактический статус.</p>
        <ul className="mt-4 space-y-3">
          {verified.map(([what, status, kind]) => (
            <li key={what} className="flex flex-col gap-2 rounded-2xl bg-white p-4 shadow-sm sm:flex-row sm:items-center sm:justify-between">
              <span className="text-sm text-slate-900">{what}</span>
              <span className={`w-fit rounded-full px-3 py-1 text-xs font-medium ${badge[kind]}`}>{status}</span>
            </li>
          ))}
        </ul>
      </section>

      <section aria-labelledby="l" className="mt-10 rounded-2xl bg-white p-6 shadow-sm">
        <h2 id="l" className="text-2xl font-semibold">Важные ограничения</h2>
        <ul className="mt-3 list-disc space-y-2 pl-5 text-sm text-slate-800">
          <li>Если приложение на детском телефоне принудительно остановлено или телефон перезагружен, родитель не сможет запустить его удалённо: Android этого не позволяет и внешних push-сервисов в проекте нет.</li>
          <li>За CGNAT мобильного оператора прямое соединение обычно невозможно без IPv6, проброса порта или собственного TURN. Приложение скажет об этом прямо и покажет, если звук идёт через TURN.</li>
          <li>Микрофон и геолокация всегда сопровождаются системным уведомлением Android. Скрытой записи в приложении нет.</li>
          <li>Запись звука других людей допустима только с их ведома и в соответствии с законом.</li>
        </ul>
      </section>
    </main>
  );
}
