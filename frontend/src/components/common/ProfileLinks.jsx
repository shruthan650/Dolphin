import Icon from './Icon';
import { safeHref } from '../../utils/validation';

/** A student's GitHub and LeetCode profile links. */
export default function ProfileLinks({ githubUrl, leetCodeUrl }) {
  const githubHref = safeHref(githubUrl);
  const leetCodeHref = safeHref(leetCodeUrl);
  if (!githubHref && !leetCodeHref) return <p className="muted">No coding profiles added yet.</p>;
  return (
    <div className="project-links profile-links">
      {githubHref && (
        <a href={githubHref} target="_blank" rel="noopener noreferrer">
          <Icon name="github" size={16} /> GitHub
        </a>
      )}
      {leetCodeHref && (
        <a href={leetCodeHref} target="_blank" rel="noopener noreferrer">
          <Icon name="code" size={16} /> LeetCode
        </a>
      )}
    </div>
  );
}
