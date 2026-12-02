export type ReadingPreviewData = {
  draft: boolean; title: string; summary: string | null;
  paragraphs: { heading: string | null; body: string; translations: { language: string; text: string }[] }[];
};

export type ExercisePreviewData = {
  draft: boolean; title: string; summary: string | null;
  availableModes: ("LEARNING" | "EXAM")[]; examDurationSeconds?: number | null;
  groups: {
    instructions: string | null;
    questions: { prompt: string; instructions: string | null; options: { content: string }[]; maxWords?: number | null }[];
  }[];
};

export function ReadingPreviewContent({ value }: { value: ReadingPreviewData }) {
  return <>
    <h3>{value.title}</h3>{value.summary && <p>{value.summary}</p>}
    {value.paragraphs.map((paragraph, index) => <article key={index}>
      {paragraph.heading && <h4>{paragraph.heading}</h4>}<p className="staff-text">{paragraph.body}</p>
      {paragraph.translations.map(translation => <details key={translation.language}>
        <summary>Translation ({translation.language})</summary>
        <p className="staff-text" lang={translation.language}>{translation.text}</p>
      </details>)}
    </article>)}
  </>;
}

export function ExercisePreviewContent({ value }: { value: ExercisePreviewData }) {
  return <>
    <h3>{value.title}</h3>{value.summary && <p>{value.summary}</p>}
    {!!value.availableModes.length && <p>{value.availableModes.map(mode => mode === "EXAM" ? "Exam" : "Learning").join(" · ")}
      {value.examDurationSeconds != null && " · " + value.examDurationSeconds + " seconds"}</p>}
    {!value.groups.length && <p>No questions yet</p>}
    {value.groups.map((group, index) => <section key={index} aria-label={"Preview group " + (index + 1)}>
      {group.instructions && <p>{group.instructions}</p>}
      <ol>{group.questions.map((question, at) => <li key={at}>
        <p className="staff-text">{question.prompt}</p>{question.instructions && <p>{question.instructions}</p>}
        {!!question.options?.length && <ul>{question.options.map((option, position) => <li key={position}>{option.content}</li>)}</ul>}
        {question.maxWords != null && <small>Maximum words {question.maxWords}</small>}
      </li>)}</ol>
    </section>)}
  </>;
}
