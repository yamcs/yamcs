import { AsyncPipe } from '@angular/common';
import {
  Component,
  forwardRef,
  input,
  model,
  OnDestroy,
  output,
  signal,
  viewChild,
} from '@angular/core';
import {
  ControlValueAccessor,
  FormControl,
  NG_VALUE_ACCESSOR,
  ReactiveFormsModule,
} from '@angular/forms';
import { MatMenu, MatMenuItem, MatMenuTrigger } from '@angular/material/menu';
import { Completion } from '@codemirror/autocomplete';
import { BehaviorSubject, debounceTime, Subscription } from 'rxjs';
import { YaButtonGroup } from '../button-group/button-group.component';
import { YaButton } from '../button/button.component';
import { YaFilterInput } from '../filter/filter-input.component';
import { YaFilterTextarea } from '../filter/filter-textarea.component';
import { FilterErrorMark } from '../filter/FilterErrorMark';
import { YaIconButton } from '../icon-button/icon-button.component';

interface ErrorState {
  message: string;
  context?: FilterErrorMark;
}

@Component({
  selector: 'ya-search-filter2',
  templateUrl: './search-filter2.component.html',
  styleUrl: './search-filter2.component.css',
  providers: [
    {
      provide: NG_VALUE_ACCESSOR,
      useExisting: forwardRef(() => YaSearchFilter2),
      multi: true,
    },
  ],
  imports: [
    AsyncPipe,
    MatMenu,
    MatMenuItem,
    MatMenuTrigger,
    ReactiveFormsModule,
    YaButton,
    YaButtonGroup,
    YaFilterInput,
    YaFilterTextarea,
    YaIconButton,
  ],
})
export class YaSearchFilter2 implements ControlValueAccessor, OnDestroy {
  placeholder = input<string>('Filter');
  width = input<string>('100%');
  debounceTime = input<number>(400);
  expanded = model<boolean>(false);
  completions = input<Completion[]>();

  /**
   * True if an unsubmitted filter is pending
   */
  dirty = signal<boolean>(false);

  /**
   * Latest typed value (including, before the user has pressed search).
   *
   * By default, debounced at 400ms.
   */
  typedValue = output<string>();

  /**
   * True if the current filter field is empty. This uses the
   * typed value, rather than the submitted value.
   */
  empty = signal<boolean>(false);

  /**
   * Actual current value (when search is pressed).
   *
   * Shouldn't need to be stored, but we do it so that we can
   * detect dirty flag.
   */
  private value: string;

  /**
   * Last value emitted via typedValue, i.e. the last value
   * that a parent may have requested a parse for.
   */
  private lastTypedValue: string | undefined;

  public onelineFilterInput = viewChild<YaFilterInput>('oneline');

  // Keep this a subject, not a signal.
  // When it's a signal, mysterious things happen with CM duplicating.
  errorState$ = new BehaviorSubject<ErrorState | null>(null);

  private onChange = (_: string | null) => {};

  // Form model, either managed with an HTML Input, or a CodeMirror editor.
  // This control updates instantly, as opposed to the exposed value.
  formControl = new FormControl<string | null>(null);

  private subscriptions: Subscription[] = [];

  constructor() {
    const formSubscription = this.formControl.valueChanges.subscribe(
      (value) => {
        this.empty.set(!!value);
        this.dirty.set((this.value || '') !== (value || ''));
      },
    );
    this.subscriptions.push(formSubscription);

    const delayedFormSubscription = this.formControl.valueChanges
      .pipe(debounceTime(this.debounceTime()))
      .subscribe((value) => {
        this.lastTypedValue = value || '';
        this.typedValue.emit(this.lastTypedValue);
      });
    this.subscriptions.push(delayedFormSubscription);
  }

  /**
   * Returns the currently visible value (could be unsubmitted).
   */
  getTypedValue() {
    return this.formControl.value;
  }

  /**
   * Shows a parse error. If provided, `filter` is the text that was
   * parsed, and the error is ignored when it no longer matches.
   */
  addErrorMark(message: string, context: FilterErrorMark, filter?: string) {
    if (this.isParseResultStale(filter)) {
      return;
    }
    this.errorState$.next({ message, context });
  }

  /**
   * Clears a parse error. If provided, `filter` is the text that was
   * parsed, and the request is ignored when it no longer matches.
   */
  clearErrorMark(filter?: string) {
    if (this.isParseResultStale(filter)) {
      return;
    }
    this.errorState$.next(null);
  }

  /**
   * True if a parse result relates to older text. A fresh result will
   * follow once the current value is emitted via typedValue.
   *
   * Without the parsed filter (older servers), this falls back to checking
   * whether the text was edited after the last typedValue emission.
   */
  private isParseResultStale(filter?: string) {
    const current = this.formControl.value || '';
    if (filter !== undefined) {
      return filter !== current;
    }
    return this.lastTypedValue !== undefined && this.lastTypedValue !== current;
  }

  getValue() {
    return this.formControl.value;
  }

  writeValue(value: any) {
    this.value = value ?? null;
    this.formControl.setValue(this.value);

    if ((this.value || '').indexOf('\n') !== -1) {
      this.expanded.set(true);
    }
  }

  registerOnChange(fn: any) {
    this.onChange = fn;
  }

  registerOnTouched(fn: any) {}

  doSearch() {
    if (this.errorState$.value) {
      return;
    }

    this.value = this.formControl.value ?? '';
    this.onChange(this.value);
    this.dirty.set(false);
  }

  ngOnDestroy() {
    this.subscriptions.forEach((s) => s.unsubscribe());
  }
}
