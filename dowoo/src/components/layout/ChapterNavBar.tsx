import Button from '../ui/Button'

export interface ChapterNavBarProps {
  onPrevChapter: () => void
  onNextChapter: () => void
  fontColor?: string
  // 값을 주면 챕터 끝에 놓이는 대신 화면 아래에 고정되고, 상단바처럼 이 값에 따라 들어갔다 나온다.
  hidden?: boolean
}

export default function ChapterNavBar({ onPrevChapter, onNextChapter, fontColor, hidden }: ChapterNavBarProps) {
  const buttons = (
    <>
      <Button variant="ghost" onClick={onPrevChapter} style={{ color: fontColor }}>
        ◀ 이전편
      </Button>
      <Button variant="ghost" onClick={onNextChapter} style={{ color: fontColor }}>
        다음편 ▶
      </Button>
    </>
  )

  if (hidden === undefined) {
    return (
      <div className="mt-8 flex items-center justify-between gap-3 border-t border-gray-200 pt-4 dark:border-gray-800">
        {buttons}
      </div>
    )
  }

  return (
    <nav
      inert={hidden}
      className={`fixed inset-x-0 bottom-0 z-40 border-t border-gray-200 bg-chrome transition-transform duration-300 dark:border-gray-800 dark:bg-gray-900 ${
        hidden ? 'translate-y-full' : 'translate-y-0'
      }`}
    >
      <div className="mx-auto flex max-w-3xl items-center justify-between gap-3 px-4 py-2">{buttons}</div>
    </nav>
  )
}
