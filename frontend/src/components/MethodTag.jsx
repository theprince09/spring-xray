export default function MethodTag({ method }) {
  return <span className={`method method--${method.toLowerCase()}`}>{method}</span>;
}
