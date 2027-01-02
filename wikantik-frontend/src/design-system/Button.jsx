import { forwardRef } from 'react';

const VARIANT_CLASS = {
  primary: 'btn-primary',
  default: 'btn-secondary',
  subtle: 'btn-ghost',
  danger: 'btn-danger',
};

/** The one button. `loading` disables it and marks it busy. */
const Button = forwardRef(function Button(
  { variant = 'default', size = 'md', loading = false, type = 'button', className = '', children, disabled, ...rest },
  ref,
) {
  const classes = ['btn', VARIANT_CLASS[variant] ?? VARIANT_CLASS.default, size === 'sm' ? 'btn-sm' : '', className]
    .filter(Boolean)
    .join(' ');
  return (
    <button
      ref={ref}
      type={type}
      className={classes}
      disabled={disabled || loading}
      aria-busy={loading ? 'true' : undefined}
      {...rest}
    >
      {children}
    </button>
  );
});

export default Button;
