&НаСервере
Процедура ПриСозданииНаСервере(Отказ, СтандартнаяОбработка)
	СписокРолей = Элементы.РольТСД.СписокВыбора;
	СписокРолей.Добавить("RECEIVER", НСтр("ru = 'Приёмщик'; en = 'Receiver'; ro = 'Operator recepție'"));
	СписокРолей.Добавить("PICKER", НСтр("ru = 'Комплектовщик'; en = 'Picker'; ro = 'Operator pregătire comenzi'"));
	СписокРолей.Добавить("SHIFT_LEAD", НСтр("ru = 'Старший смены'; en = 'Shift lead'; ro = 'Șef de tură'"));
	СписокРолей.Добавить("ADMIN", НСтр("ru = 'Администратор ТСД'; en = 'TSD administrator'; ro = 'Administrator TSD'"));

	Если ПустаяСтрока(Запись.РольТСД) Тогда
		Запись.РольТСД = "RECEIVER";
	КонецЕсли;
	Элементы.ПодсказкаРоли.Заголовок = ТекстПодсказкиРоли(Запись.РольТСД);
КонецПроцедуры

&НаКлиенте
Процедура РольПриИзменении(Элемент)
	Элементы.ПодсказкаРоли.Заголовок = ТекстПодсказкиРоли(Запись.РольТСД);
КонецПроцедуры

&НаСервере
Процедура ПередЗаписьюНаСервере(Отказ, ТекущийОбъект, ПараметрыЗаписи)
	Если Элементы.РольТСД.СписокВыбора.НайтиПоЗначению(ТекущийОбъект.РольТСД) = Неопределено Тогда
		Отказ = Истина;
		Сообщение = Новый СообщениеПользователю;
		Сообщение.Текст = ТекстПодсказкиРоли(ТекущийОбъект.РольТСД);
		Сообщение.Поле = "Запись.РольТСД";
		Сообщение.Сообщить();
	КонецЕсли;
КонецПроцедуры


&НаКлиентеНаСервереБезКонтекста
Функция ТекстПодсказкиРоли(Роль)
	Если Роль = "RECEIVER" Тогда
		Возврат НСтр("ru = 'Для сотрудника, который принимает товар. Выдайте право на приёмку в правилах доступа.';
			|en = 'For staff who receive goods. Grant receiving in the access rules.';
			|ro = 'Pentru personalul care recepționează marfa. Acordați dreptul de recepție în regulile de acces.'");
	ИначеЕсли Роль = "PICKER" Тогда
		Возврат НСтр("ru = 'Для сотрудника, который собирает и отгружает заказы. Выдайте право на отгрузку в правилах доступа.';
			|en = 'For staff who pick and ship orders. Grant shipping in the access rules.';
			|ro = 'Pentru personalul care pregătește și expediază comenzi. Acordați dreptul de expediere în regulile de acces.'");
	ИначеЕсли Роль = "SHIFT_LEAD" Тогда
		Возврат НСтр("ru = 'Для руководителя смены. Видит также задания коллег в пределах своих правил доступа.';
			|en = 'For shift leads. Includes tasks assigned to colleagues within the access granted by their rules.';
			|ro = 'Pentru șefii de tură. Include sarcinile colegilor în limitele regulilor de acces proprii.'");
	ИначеЕсли Роль = "ADMIN" Тогда
		Возврат НСтр("ru = 'Для администратора ТСД. Доступ ко всем операциям и организациям на складе терминала.';
			|en = 'For TSD administrators. All operations and organizations at the terminal warehouse are accessible.';
			|ro = 'Pentru administratorii TSD. Acces la toate operațiunile și organizațiile din depozitul terminalului.'");
	КонецЕсли;

	Возврат НСтр("ru = 'Выберите роль ТСД из списка.'; en = 'Select a TSD role from the list.'; ro = 'Selectați un rol TSD din listă.'");
КонецФункции
