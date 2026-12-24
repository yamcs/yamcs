import { Component, signal } from '@angular/core';
import { outputFromObservable } from '@angular/core/rxjs-interop';
import {
  UntypedFormBuilder,
  UntypedFormGroup,
  Validators,
} from '@angular/forms';
import {
  MessageService,
  SaveTimelineBandRequest,
  WebappSdkModule,
  YamcsService,
  YaSelectOption,
} from '@yamcs/webapp-sdk';
import { map, Observable } from 'rxjs';

@Component({
  selector: 'app-create-onboard-schedule-band',
  templateUrl: './create-onboard-schedule-band.component.html',
  imports: [WebappSdkModule],
})
export class CreateOnboardScheduleBandComponent {
  /**
   * Emits form valid changes
   */
  validChange = outputFromObservable(this.createStatusObservable());

  form: UntypedFormGroup;

  schedulerOptions = signal<YaSelectOption[]>([]);

  constructor(
    formBuilder: UntypedFormBuilder,
    yamcs: YamcsService,
    messageService: MessageService,
  ) {
    this.form = formBuilder.group({
      name: ['', [Validators.required]],
      description: '',
      properties: formBuilder.group({
        scheduler: ['', [Validators.required]],
      }),
    });

    yamcs.yamcsClient
      .getOnboardSchedulers(yamcs.instance!)
      .then((schedulers) => {
        this.schedulerOptions.set(
          schedulers.map(({ name }) => ({ id: name, label: name })),
        );
        if (schedulers.length) {
          this.form.patchValue({ properties: { scheduler: schedulers[0].name } });
        }
      })
      .catch((err) => messageService.showError(err));
  }

  private createStatusObservable() {
    return new Observable<boolean>((sub) => {
      this.form.statusChanges
        .pipe(map((status) => status === 'VALID'))
        .subscribe(sub);
    });
  }

  createRequest(): SaveTimelineBandRequest {
    const formValue = this.form.value;
    return {
      name: formValue.name,
      description: formValue.description,
      type: 'ONBOARD_SCHEDULE_BAND',
      shared: true,
      properties: formValue.properties,
    };
  }
}
